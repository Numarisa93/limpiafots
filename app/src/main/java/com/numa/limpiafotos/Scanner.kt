package com.numa.limpiafotos

import android.content.ContentResolver
import android.content.ContentUris
import android.graphics.Bitmap
import android.net.Uri
import android.provider.MediaStore
import android.util.Size
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicInteger

/** Ajusta aquí la sensibilidad de la detección. */
object Umbrales {
    /** Varianza del laplaciano por debajo de esto = borrosa. Súbelo para marcar más fotos. */
    const val NITIDEZ_MIN = 60.0

    /** Brillo medio (0-255) por debajo de esto = oscura. */
    const val BRILLO_MIN = 40.0

    /** Bits distintos máximos en el hash perceptual para considerar dos fotos parecidas. */
    const val BITS_PARECIDAS = 6
}

data class Photo(
    val id: Long,
    val uri: Uri,
    val name: String,
    val size: Long,
    val date: Long,
    val width: Int,
    val height: Int,
    val folder: String,
    val isScreenshot: Boolean,
    val sharpness: Double = 0.0,
    val brightness: Double = 0.0,
    val dHash: Long = 0L,
    val analyzed: Boolean = false,
)

/** Grupo de fotos iguales o parecidas. keeperId = la que se recomienda conservar. */
data class Group(val photos: List<Photo>, val keeperId: Long)

data class ScanResult(
    val total: Int,
    val duplicates: List<Group>,
    val similar: List<Group>,
    val blurry: List<Photo>,
    val dark: List<Photo>,
    val screenshots: List<Photo>,
) {
    val byId: Map<Long, Photo> by lazy {
        (duplicates.flatMap { it.photos } + similar.flatMap { it.photos } + blurry + dark + screenshots)
            .associateBy { it.id }
    }

    fun without(ids: Set<Long>): ScanResult {
        fun List<Group>.clean(): List<Group> = mapNotNull { g ->
            val left = g.photos.filter { it.id !in ids }
            when {
                left.size < 2 -> null
                left.any { it.id == g.keeperId } -> Group(left, g.keeperId)
                else -> Group(left, left.first().id)
            }
        }
        return copy(
            duplicates = duplicates.clean(),
            similar = similar.clean(),
            blurry = blurry.filter { it.id !in ids },
            dark = dark.filter { it.id !in ids },
            screenshots = screenshots.filter { it.id !in ids },
        )
    }

    companion object {
        val EMPTY = ScanResult(0, emptyList(), emptyList(), emptyList(), emptyList(), emptyList())
    }
}

class Scanner(private val cr: ContentResolver) {

    private val collection: Uri = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)

    suspend fun scan(onProgress: (Float, String) -> Unit): ScanResult = withContext(Dispatchers.IO) {
        onProgress(0f, "Leyendo la galería…")
        val photos = query()
        val total = photos.size
        if (total == 0) return@withContext ScanResult.EMPTY

        // 1. Análisis de cada foto (nitidez, brillo, hash perceptual) en paralelo
        val sem = Semaphore(6)
        val done = AtomicInteger()
        val analyzed = coroutineScope {
            photos.map { p ->
                async {
                    val r = sem.withPermit { analyze(p) }
                    val d = done.incrementAndGet()
                    if (d % 25 == 0 || d == total) onProgress(0.8f * d / total, "Analizando $d de $total fotos")
                    r
                }
            }.awaitAll()
        }

        // 2. Duplicados exactos: mismo tamaño -> mismo MD5
        onProgress(0.8f, "Buscando duplicados exactos…")
        val sameSize = analyzed.filter { it.size > 0 }.groupBy { it.size }.values.filter { it.size > 1 }.flatten()
        val hashed = AtomicInteger()
        val withMd5 = coroutineScope {
            sameSize.map { p ->
                async {
                    val h = sem.withPermit { md5(p.uri) }
                    val d = hashed.incrementAndGet()
                    if (d % 10 == 0) onProgress(0.8f + 0.1f * d / sameSize.size, "Comparando posibles duplicados $d de ${sameSize.size}")
                    p to h
                }
            }.awaitAll()
        }
        val duplicates = withMd5
            .filter { it.second != null }
            .groupBy({ it.second!! }, { it.first })
            .values.filter { it.size > 1 }
            .map { g ->
                val sorted = g.sortedWith(compareBy<Photo>({ it.date }, { it.name.length }))
                Group(sorted, sorted.first().id)
            }
            .sortedByDescending { g -> g.photos.drop(1).sumOf { it.size } }

        // 3. Parecidas: distancia de Hamming entre dHash (union-find)
        onProgress(0.92f, "Buscando fotos parecidas…")
        val dupExtras = duplicates.flatMap { g -> g.photos.filter { it.id != g.keeperId } }.map { it.id }.toSet()
        val cands = analyzed.filter {
            it.analyzed && it.id !in dupExtras && java.lang.Long.bitCount(it.dHash) in 4..60
        }
        val parent = IntArray(cands.size) { it }
        fun find(x: Int): Int {
            var r = x
            while (parent[r] != r) {
                parent[r] = parent[parent[r]]
                r = parent[r]
            }
            return r
        }
        for (i in cands.indices) {
            if (i % 200 == 0) ensureActive()
            val hi = cands[i].dHash
            for (j in i + 1 until cands.size) {
                if (java.lang.Long.bitCount(hi xor cands[j].dHash) <= Umbrales.BITS_PARECIDAS) {
                    val a = find(i)
                    val b = find(j)
                    if (a != b) parent[a] = b
                }
            }
        }
        val similar = cands.indices.groupBy { find(it) }.values
            .filter { it.size > 1 }
            .map { idx ->
                val ps = idx.map { cands[it] }
                    .sortedWith(compareByDescending<Photo> { it.sharpness }.thenByDescending { it.size })
                Group(ps, ps.first().id)
            }
            .sortedByDescending { it.photos.size }

        // 4. Borrosas, oscuras y capturas
        val dark = analyzed.filter { it.analyzed && it.brightness < Umbrales.BRILLO_MIN }.sortedBy { it.brightness }
        val blurry = analyzed.filter {
            it.analyzed && !it.isScreenshot && it.brightness >= Umbrales.BRILLO_MIN && it.sharpness < Umbrales.NITIDEZ_MIN
        }.sortedBy { it.sharpness }
        val screenshots = analyzed.filter { it.isScreenshot }.sortedByDescending { it.size }

        onProgress(1f, "Listo")
        ScanResult(total, duplicates, similar, blurry, dark, screenshots)
    }

    private fun query(): List<Photo> {
        val projection = arrayOf(
            MediaStore.MediaColumns._ID,
            MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.SIZE,
            MediaStore.MediaColumns.DATE_TAKEN,
            MediaStore.MediaColumns.DATE_ADDED,
            MediaStore.MediaColumns.WIDTH,
            MediaStore.MediaColumns.HEIGHT,
            MediaStore.MediaColumns.RELATIVE_PATH,
        )
        val out = ArrayList<Photo>()
        cr.query(collection, projection, null, null, "${MediaStore.MediaColumns.DATE_ADDED} DESC")?.use { c ->
            val iId = c.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
            val iName = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
            val iSize = c.getColumnIndexOrThrow(MediaStore.MediaColumns.SIZE)
            val iTaken = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_TAKEN)
            val iAdded = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_ADDED)
            val iW = c.getColumnIndexOrThrow(MediaStore.MediaColumns.WIDTH)
            val iH = c.getColumnIndexOrThrow(MediaStore.MediaColumns.HEIGHT)
            val iPath = c.getColumnIndexOrThrow(MediaStore.MediaColumns.RELATIVE_PATH)
            while (c.moveToNext()) {
                val id = c.getLong(iId)
                val name = c.getString(iName) ?: ""
                val path = c.getString(iPath) ?: ""
                val taken = c.getLong(iTaken)
                val added = c.getLong(iAdded) * 1000L
                out += Photo(
                    id = id,
                    uri = ContentUris.withAppendedId(collection, id),
                    name = name,
                    size = c.getLong(iSize),
                    date = if (taken > 0) taken else added,
                    width = c.getInt(iW),
                    height = c.getInt(iH),
                    folder = path,
                    isScreenshot = path.contains("screenshot", ignoreCase = true) ||
                        name.startsWith("screenshot", ignoreCase = true) ||
                        name.startsWith("captura", ignoreCase = true),
                )
            }
        }
        return out
    }

    private fun analyze(p: Photo): Photo {
        val raw: Bitmap = try {
            cr.loadThumbnail(p.uri, Size(512, 512), null)
        } catch (e: Exception) {
            return p
        }
        val bmp: Bitmap = if (raw.config == Bitmap.Config.HARDWARE) raw.copy(Bitmap.Config.ARGB_8888, false) else raw
        try {
            val w = bmp.width
            val h = bmp.height
            if (w < 9 || h < 8) return p

            val px = IntArray(w * h)
            bmp.getPixels(px, 0, w, 0, 0, w, h)
            val g = FloatArray(w * h)
            var sum = 0.0
            for (i in px.indices) {
                val v = lum(px[i]).toFloat()
                g[i] = v
                sum += v
            }
            val brightness = sum / g.size

            // Varianza del laplaciano (algoritmo de Welford)
            var n = 0
            var mean = 0.0
            var m2 = 0.0
            for (y in 1 until h - 1) {
                for (x in 1 until w - 1) {
                    val i = y * w + x
                    val l = (4f * g[i] - g[i - 1] - g[i + 1] - g[i - w] - g[i + w]).toDouble()
                    n++
                    val d = l - mean
                    mean += d / n
                    m2 += d * (l - mean)
                }
            }
            val sharpness = if (n > 1) m2 / (n - 1) else 0.0

            // dHash 64 bits
            val tiny = Bitmap.createScaledBitmap(bmp, 9, 8, true)
            val tp = IntArray(72)
            tiny.getPixels(tp, 0, 9, 0, 0, 9, 8)
            if (tiny !== bmp) tiny.recycle()
            var hash = 0L
            var bit = 0
            for (y in 0 until 8) {
                for (x in 0 until 8) {
                    if (lum(tp[y * 9 + x]) > lum(tp[y * 9 + x + 1])) hash = hash or (1L shl bit)
                    bit++
                }
            }
            return p.copy(sharpness = sharpness, brightness = brightness, dHash = hash, analyzed = true)
        } catch (e: Exception) {
            return p
        } finally {
            if (bmp !== raw) bmp.recycle()
            raw.recycle()
        }
    }

    private fun lum(c: Int): Int =
        (((c shr 16) and 0xff) * 299 + ((c shr 8) and 0xff) * 587 + (c and 0xff) * 114) / 1000

    private fun md5(uri: Uri): String? = try {
        cr.openInputStream(uri)?.use { s ->
            val md = MessageDigest.getInstance("MD5")
            val buf = ByteArray(64 * 1024)
            while (true) {
                val r = s.read(buf)
                if (r == -1) break
                md.update(buf, 0, r)
            }
            md.digest().joinToString("") { "%02x".format(it) }
        }
    } catch (e: Exception) {
        null
    }
}
