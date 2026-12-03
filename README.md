# Limpia Fotos

App de Android para limpiar la galería del móvil: encuentra fotos repetidas, parecidas, borrosas, oscuras y capturas de pantalla, y te deja quitarlas en pocos toques.

## Qué hace

- **Duplicadas exactas**: fotos idénticas byte a byte (se comparan por su huella MD5).
- **Parecidas / ráfagas**: fotos casi iguales (varias tomas seguidas, la misma foto recortada o recomprimida). Se detectan con un hash perceptual (dHash).
- **Borrosas**: se mide la nitidez con la varianza del laplaciano; si es baja, la foto está desenfocada o movida.
- **Oscuras**: fotos con un brillo medio muy bajo (bolsillo, tapa del objetivo, de noche sin luz).
- **Capturas de pantalla**: las que guarda el sistema en la carpeta de capturas.

Todo se analiza **en el propio móvil**. Ninguna foto sale del teléfono ni se sube a ningún sitio.

Cómo funciona la selección:

- La app **solo marca automáticamente las duplicadas exactas**, y siempre deja la original. El resto (parecidas, borrosas, oscuras, capturas) lo eliges tú.
- Por defecto las fotos van a la **papelera del sistema**, donde se quedan **30 días** por si te arrepientes. Hay un interruptor para **borrar para siempre** si lo prefieres.
- **Mantén pulsada una foto** para abrirla en grande y verla bien antes de decidir.

## Cómo conseguir la APK

### Opción A: sin instalar nada (GitHub)

1. Crea un repositorio en GitHub (puede ser privado) y sube **toda la carpeta `LimpiaFotos`** tal cual.
2. Ve a la pestaña **Actions** del repositorio. La compilación arranca sola al subir los archivos (tarda unos minutos). Si no arranca, entra en "Build APK" y pulsa **Run workflow**.
3. Cuando termine (marca verde), entra en esa ejecución y, abajo del todo, en **Artifacts**, descarga **LimpiaFotos-apk**.
4. Es un `.zip`: descomprímelo y dentro tienes `app-debug.apk`.

### Opción B: con Android Studio

1. Instala [Android Studio](https://developer.android.com/studio).
2. **File → Open** y elige la carpeta `LimpiaFotos`.
3. Espera a que termine la sincronización (barra de abajo). Si te pide crear el *Gradle wrapper*, acepta.
4. Menú **Build → Build APK(s)**. Al terminar, pulsa "locate" en el aviso para ver el archivo `app-debug.apk`.

## Cómo instalarla

1. Pasa el `app-debug.apk` al móvil (por cable, Google Drive, Telegram, correo...).
2. Ábrelo desde el móvil.
3. Si te avisa, permite **"Instalar apps de origen desconocido"** para la app con la que lo has abierto, y vuelve a pulsar instalar.
4. Al abrir Limpia Fotos, dale permiso para acceder a tus fotos.

Requiere **Android 11 o superior**.

## Ajustes (para afinar la detección)

Los umbrales están en el objeto `Umbrales` del archivo `app/src/main/java/com/numa/limpiafotos/Scanner.kt`. Cambia el número, guarda y vuelve a compilar.

| Ajuste | Valor por defecto | Qué pasa si lo subes | Qué pasa si lo bajas |
|---|---|---|---|
| `NITIDEZ_MIN` | `60.0` | Más fotos se consideran borrosas (más estricto con la nitidez). | Solo marca como borrosas las muy desenfocadas. |
| `BRILLO_MIN` | `40.0` | Más fotos se consideran oscuras (incluye fotos de noche normales). | Solo marca las casi negras. |
| `BITS_PARECIDAS` | `6` | Agrupa como "parecidas" fotos más distintas entre sí (más grupos, más falsos positivos). | Solo agrupa fotos casi idénticas. |

Consejo: cambia los valores poco a poco (por ejemplo, de 10 en 10 en nitidez y brillo, de 1 en 1 en `BITS_PARECIDAS`) y prueba.
