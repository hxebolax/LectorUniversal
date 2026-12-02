# Lector Universal para Android

**Libros, documentos, audiolibros, podcasts, noticias y radio en una sola app, pensada desde el principio para usarse con TalkBack.**

Lector Universal es una app Android hecha por y para personas ciegas o con baja visión. Lee casi cualquier formato de libro o documento, los lee en voz alta, reproduce audiolibros y libros DAISY, y además tiene un cliente de podcasts, un lector de noticias (RSS) y una radio con más de 50.000 emisoras de todo el mundo. Todo funciona igual en cada sección y todo se maneja con TalkBack, un teclado o Switch Access.

- Versión actual: **1.0.10** · [Descargar el APK](https://github.com/hxebolax/LectorUniversal/releases/latest)
- Android 7.0 (API 24) o posterior. Probada en Android 15.
- Idiomas: español (principal) e inglés.
- Autor: Héctor J. Benítez Corredera.
- Licencia: [GNU GPL versión 3](LICENSE), software libre.

---

## Índice

- [Para quien usa la app](#para-quien-usa-la-app)
  - [Qué vas a encontrar](#qué-vas-a-encontrar)
  - [Accesibilidad](#accesibilidad)
  - [Instalar y actualizar](#instalar-y-actualizar)
  - [Privacidad](#privacidad)
- [Para quien quiere compilarla](#para-quien-quiere-compilarla)
  - [Requisitos](#requisitos)
  - [Compilar con compilar.bat (Windows)](#compilar-con-compilarbat-windows)
  - [Compilar a mano con Gradle](#compilar-a-mano-con-gradle)
  - [Firma](#firma)
  - [Pruebas](#pruebas)
  - [Publicar una versión](#publicar-una-versión)
  - [Estructura del código](#estructura-del-código)
  - [Normas del proyecto](#normas-del-proyecto)
  - [Traducir la app](#traducir-la-app)
- [Licencia](#licencia)
- [Colaborar](#colaborar)
- [Créditos y licencias de terceros](#créditos-y-licencias-de-terceros)
- [English summary](#english-summary)

---

## Para quien usa la app

### Qué vas a encontrar

La app tiene cinco **secciones**, como cinco apps en una: Biblioteca, Compartidos, Podcasts, Noticias y Radio. En todas, «Abrir menú» está arriba a la izquierda y las pestañas de la sección están abajo, siempre a la vista. Encima de las pestañas, un **mini reproductor** muestra lo que suena (un libro leído en voz alta, un audiolibro, un episodio o la radio) con Pausar, Detener y volver a su pantalla. Sigue ahí al cambiar de sección: puedes escuchar la radio mientras lees las noticias.

#### Portada

La app se abre en la **Portada** (o, si lo eliges en Ajustes, directamente en una sección o en la última que usaste, y el icono tiene accesos directos a cada sección): lo más a mano de cada sección en una sola pantalla (los libros que estás leyendo, los episodios a medias, en la cola o nuevos, las últimas noticias sin leer y tus emisoras favoritas). Cada sección empieza con un encabezado, para saltar de una a otra con TalkBack, que abre la sección entera. Atrás desde cualquier sección vuelve a la Portada (o sale, desde la sección en la que se abre la app, si así lo eliges), y desde la Portada sale de la app. En Ajustes eliges el orden de las secciones (el del menú lateral, la Portada y las estadísticas) y cuáles salen en la Portada.

Las **estadísticas** (menú lateral) son de todas las secciones: tiempo leyendo, escuchando podcasts o la radio y con las noticias, hoy, en 7 días, este mes y en total, con rachas y lo más leído o escuchado.

#### Biblioteca

- **Formatos**: EPUB 2 y 3, PDF (también escaneados, con reconocimiento de texto sin internet), Word (DOCX y DOC antiguo), OpenDocument (ODT, ODS, ODP), RTF, texto, HTML, Markdown, FictionBook (FB2), Kindle (MOBI, AZW, AZW3, PRC, PDB), CHM, PowerPoint, Excel, CSV, cómics (CBZ), ZIP, **DAISY 2.02 y 3**, **EPUB 3 con narración sincronizada**, **libros en braille** (BRA y BAN de la ONCE, BRF y PEF, pasados a texto) y audiolibros **M4B y MP3** con capítulos.
- Pestañas Leyendo, Biblioteca (con carpetas), Marcadores y Catálogos (OPDS y bibliotecas web como Tiflolibros o la Biblioteca Digital de la ONCE).
- **Catálogos OPDS 1.2 y 2.0 completos**: añade cualquier catálogo (Calibre, Calibre-Web, Kavita, Komga, COPS, Stump, Grimmory, Project Gutenberg, Open Library…) con su dirección o la portada de tu servidor; entrar con usuario y contraseña (HTTP Basic, Digest y OAuth de Authentication for OPDS, con el documento de autenticación del catálogo); grupos, filtros y órdenes, atajos (novedades, populares, tu estantería…), páginas, búsqueda avanzada por título y autor, buscar en todos tus catálogos a la vez, ficha completa del libro, préstamos, muestras, compra en la web, cómics por streaming (OPDS-PSE), registros de catálogos, descargar todos los libros de una lista, aviso de DRM y catálogos sugeridos.
- **Servidores de biblioteca** con su propia API para apps: listas Quiero leer y Leídos, notas, comentarios, recomendaciones, peticiones, seguimiento de series y autores, envío al Kindle y Recomiéndame algo, con los códigos de sesión cifrados con el llavero de Android y fuera de las copias.
- **Ordenar** por título, autor, nombre del archivo (sin mirar los metadatos), fecha, progreso, formato o tamaño, con orden natural («Capítulo 2» antes que «Capítulo 10»), orden inverso y, si quieres, el nombre del archivo en lugar del título. La vista elegida (por carpetas, autores, series, colecciones…) se recuerda al volver a abrir la app.
- **Tipos**: Libros, Documentos, Audiolibros, Páginas web y los tipos propios que crees, cada uno en su pestaña arriba de la Biblioteca y con sus carpetas. Las pestañas se ven siempre enteras (las que no caben van a «Más») y se ordenan, ocultan o crean en Ajustes.
- Escanear documentos con la cámara con guía de voz y, opcionalmente, buscar todos los libros del dispositivo estén donde estén.
- Carpetas vigiladas, colecciones, series, estadísticas de lectura y sincronización con tu propio servidor (WebDAV).
- **Paquetes .vupaq**, compatibles con el [Visor Universal para Windows](https://github.com/hxebolax/VisorUniversal): un solo archivo con el libro y todo lo hecho en él (por dónde vas, marcadores, notas, subrayados con etiquetas, descripciones de imágenes hechas con IA y pronunciación), para pasar un libro del ordenador al móvil y al revés sin perder nada. El formato está descrito en [docs/FORMATO_PAQUETE_VUPAQ.md](docs/FORMATO_PAQUETE_VUPAQ.md).
- **Descripciones de imágenes guardadas** (hechas en el móvil o en Windows), que TalkBack y la voz leen al llegar a la imagen, y **describir todas las imágenes de un libro de una vez**, con aviso de coste (IA por internet con tu clave) o de tiempo (IA del móvil), porcentaje y Detener.

#### Lectura

- Navegación como en un lector de pantalla de escritorio: por encabezados (y por niveles), párrafos, páginas, listas, tablas, enlaces, imágenes, notas y marcadores.
- **Lectura en voz alta** con cualquier motor de voz instalado, que sigue con la pantalla apagada y responde a los botones de los auriculares; cambia de voz según el idioma de cada párrafo; diccionario de pronunciación; temporizador.
- **Voz propia de cada libro** (motor, voz, velocidad, tono, idiomas y pausas) y **voz de las noticias**; lo que no se cambia sigue a la voz general de Ajustes.
- **Voces de ElevenLabs** opcionales, con tu propia clave de API: lo leído se guarda para no gastar créditos al volver atrás y, si falla, sigue con la voz del móvil.
- **Leer con Lector Universal** desde el texto seleccionado en cualquier app, y **lectura seguida** de lo pendiente de Compartidos o de una carpeta.
- Para baja visión y dislexia: letras Atkinson Hyperlegible, OpenDyslexic y Lexend (o una tuya) y colores a tu gusto con su contraste.
- Fórmulas matemáticas leídas en voz alta, tablas con encabezados («Columna: valor») y descripción de imágenes.
- **Inteligencia artificial** opcional: la del propio móvil (Gemini Nano), una descargable que funciona sin internet (Gemma) o tus propias claves, para resumir, explicar, traducir o describir imágenes.

#### Reproductor de audio

- Audiolibros, DAISY, podcasts y el audio de las noticias con el mismo reproductor: capítulos, niveles DAISY, páginas, frases, marcadores, velocidad del 25 al 400 % sin cambiar el tono, saltar silencios, refuerzo de volumen, temporizador con bajada de volumen y **ecualizador de 10 bandas** propio (también para la radio) con 3 ajustes guardados, curvas ya hechas y un ajuste distinto por clase de audio, que nunca cambia la voz que lee los documentos.

#### Compartidos

- Lo que se comparte con la app desde otras apps o desde el navegador (un artículo, un texto, un archivo) llega aquí, sin mezclarse con la biblioteca, con las pestañas Pendientes, Leídos y Todo. Se pasa a la biblioteca, con su tipo y su carpeta, si se quiere conservar, y los leídos se pueden borrar solos.

#### Podcasts

- Suscripciones con carpetas, Novedades, Cola, Descargas, Favoritos, Historial y Descubrir (los más escuchados por categoría y buscador de podcasts y de episodios).
- Ficha completa de cada podcast antes de suscribirte, capítulos, notas, transcripciones con **subtítulos en directo** que TalkBack lee según suenan, filtros por podcast, podcasts privados, OPML y sincronización con gpodder.net o Nextcloud.

#### Noticias (RSS)

- Sin leer, Fuentes (con carpetas), Favoritos, Más tarde y Buscar. Artículo completo descargado de la web, lectura seguida en voz alta, reglas y alertas por palabras, búsquedas guardadas, OPML y sincronización con FreshRSS, The Old Reader, Miniflux o Nextcloud News.
- Webs sin RSS (por su mapa de noticias o por los artículos de su portada), fuentes de Google Noticias con el artículo completo del periódico y **leer cualquier enlace dentro de la app**.

#### Radio

- Más de 50.000 emisoras del directorio libre [radio-browser.info](https://www.radio-browser.info/), sin cuenta ni publicidad, y las que añadas tú a mano.
- Pestañas **Favoritas** (con carpetas y orden), **Explorar** (las de tu país, las más escuchadas, las más votadas, en tendencia, lo que se escucha ahora, nuevas, y por género, país o idioma), **Buscar** (por nombre con filtros de país, idioma, género, calidad y orden), **Historial** (emisoras, canciones que han sonado y grabaciones) y **Programar**.
- Reproductor en directo que se reconecta solo si se corta, dice la canción que suena, pasa a la emisora anterior o siguiente (también con los auriculares), temporizador, ecualizador del sistema y búsqueda de la canción en internet.
- **Grabar** una emisora (sin perder calidad, aunque escuches otra cosa) y **grabaciones programadas**.
- **Despertador con radio**: días de la semana, volumen que sube poco a poco, Apagar y Posponer en la pantalla de bloqueo, y alarma del móvil de reserva si no hay internet.
- Emisoras a mano con cualquier dirección (MP3, AAC, Ogg, Opus, FLAC, HLS, listas PLS, M3U, ASX y XSPF) o la web de la emisora, en la que se busca el sonido. Agente de usuario propio, redirecciones entre http y https, reserva sin cifrar si el certificado no vale y decodificador FFmpeg de reserva (MP2, AC-3…).
- Importar y exportar M3U, «Lector Universal: añadir a Radio» desde Compartir y accesos directos en la pantalla de inicio.

El **manual completo** está dentro de la app (menú lateral, Manual de uso) y en [`app/src/main/assets/manual-es.html`](app/src/main/assets/manual-es.html). Las novedades de cada versión están en [`NOVEDADES.txt`](NOVEDADES.txt).

#### Copias de seguridad

- Gestor de copias completo, para cambiar de móvil y tenerlo todo igual: se elige qué guardar (biblioteca, libros guardados en la app, podcasts, noticias, radio, grabaciones, estadísticas, ajustes, y claves y contraseñas) y, al restaurar, qué recuperar.
- Protección con contraseña: AES-256-GCM por bloques, con la clave derivada con PBKDF2-HMAC-SHA256 (600.000 vueltas). Las claves y contraseñas solo se guardan en copias con contraseña.
- La copia se comprueba entera antes de cambiar nada, y antes de restaurar se guarda cómo estaba todo para poder deshacerlo.
- En la copia de seguridad de Android (cuenta de Google y paso a un móvil nuevo), las claves y contraseñas solo van si el usuario lo elige.

### Accesibilidad

La accesibilidad no es un añadido: cada pantalla se diseña y se prueba con TalkBack.

- Cada fila de una lista es **una sola parada** que lo dice todo, con el estado primero («No leído, título, fuente, hace 5 minutos»).
- **Acciones de TalkBack** en cada elemento, y el usuario elige cuáles salen y en qué orden en cada sitio de la app (Ajustes, Acciones de TalkBack). Todo lo que se hace con un gesto también tiene botón o acción.
- Encabezados reales, nombres claros en cada botón («Emisora siguiente», «Avanzar 30 segundos»), deslizadores que dicen su valor con unidad y avanzan pasos exactos.
- Al cerrar un diálogo o una pantalla, el foco vuelve al sitio desde el que se abrió.
- Lo que tarda muestra una ventana de espera con Cancelar; los avisos no mueven el foco.
- Tema claro y oscuro con buen contraste, texto que crece hasta el 200 %, objetivos táctiles de 48 dp, uso con teclado físico.
- El audio respeta a TalkBack: baja el volumen o se pausa mientras habla (a elegir).

### Instalar y actualizar

La app no está en Google Play. Descarga el APK de la [última versión publicada en GitHub](https://github.com/hxebolax/LectorUniversal/releases/latest) y ábrelo en el móvil; la primera vez, Android pide permitir instalar aplicaciones de esa fuente.

Después **se actualiza sola**: al abrirse busca versiones nuevas, muestra qué traen y, al aceptar, descarga la actualización, comprueba que es auténtica (tamaño, SHA-256, que es esta app y que está firmada con la misma clave) y abre el instalador de Android. En Ajustes, General, eliges de dónde se actualiza:

- **Los dos** (lo normal): el servidor del autor y GitHub a la vez; ofrece la versión más nueva y, si uno no responde, usa el otro.
- **Solo el servidor propio** o **solo GitHub**.
- **Una dirección personalizada**: una carpeta web con `version.json` y el APK, o cualquier repositorio de GitHub (`https://github.com/usuario/repositorio`), por ejemplo el de tu propia compilación.

### Privacidad

- Sin publicidad, sin estadísticas de uso y sin cuentas propias. La telemetría que traen las bibliotecas de ML Kit (Google Data Transport) está desactivada: sus eventos se descartan en el propio móvil.
- Los libros, las posiciones, las notas y los ajustes se quedan en el móvil. Solo salen de él si configuras tu propia sincronización (WebDAV, una cuenta de noticias o de podcasts), usas una IA en la nube con tu clave, guardas una copia de seguridad donde tú elijas, o con la copia de seguridad de Android en tu cuenta de Google.
- Las claves y contraseñas se guardan aparte del resto de ajustes y no van en la copia de seguridad de Android, salvo que lo actives.
- Si la app se cierra de golpe, el error se guarda solo en el móvil; al abrirla te ofrece verlo y enviarlo tú. Nunca se envía nada solo.
- Con ElevenLabs (opcional), lo que se lee se envía a ElevenLabs con tu clave; con las voces del móvil no sale nada.
- Los permisos se piden al usar cada función (cámara para escanear, avisos para el despertador…) y la app sigue funcionando si los deniegas.

---

## Para quien quiere compilarla

### Requisitos

| | Versión |
|---|---|
| JDK | 17 |
| Gradle | 8.11.1 |
| Android Gradle Plugin | 8.7.3 |
| Kotlin | 2.3.21 |
| Android SDK | compileSdk y targetSdk 35, minSdk 24 |

En Windows no hace falta instalar nada: `compilar.bat` descarga un **entorno portátil** dentro de la carpeta `entorno\` (JDK, Gradle, SDK de Android, emulador y una máquina virtual de pruebas con TalkBack). Esa carpeta no se sube al repositorio.

### Compilar con compilar.bat (Windows)

Haz doble clic en `compilar.bat` y elige una opción:

1. Compilar el APK → `LectorUniversal.apk`
2. Compilar e instalar en el móvil conectado por USB (con la depuración USB activada)
3. Instalar el APK ya compilado
4. Ver móviles conectados
5. Abrir la máquina virtual de pruebas (Pixel 6, Android 15, con TalkBack)
6. Compilar, abrir el emulador, instalar y copiar libros de ejemplo (`pruebas\libros`)
7. Pasar las pruebas automáticas
8. Compilar y publicar la actualización
9. Preparar o reparar el entorno (descarga lo que falte)

También sin menú: `compilar.bat compilar`, `instalar`, `todo`, `emulador`, `probar`, `pruebas` o `publicar`.

La primera vez, ejecuta la opción 9 (o cualquier otra: si falta el entorno, se prepara solo).

### Compilar a mano con Gradle

Con un JDK 17 y el SDK de Android configurados (`ANDROID_HOME` o `local.properties` con `sdk.dir`):

```bash
gradle assembleDebug        # versión de pruebas: com.xebolax.lector.pruebas, se instala junto a la normal
gradle assembleRelease      # versión de publicación (solo arm64-v8a y armeabi-v7a)
```

El proyecto no incluye el *wrapper* de Gradle; usa Gradle 8.11.1 (el de `entorno\gradle` o el tuyo).

El servidor de actualizaciones y el repositorio de GitHub de donde se actualiza se pueden cambiar al compilar:

```bash
gradle assembleRelease -PurlActualizaciones=https://tu-servidor/LectorUniversal -PrepoGithub=usuario/repositorio
```

### Firma

La primera compilación de publicación crea la firma en `firma\` (`lector.jks` y `firma.properties`). **Guárdala en un sitio seguro y no la subas nunca**: sin ella no se puede actualizar la app instalada sin desinstalarla. `firma\`, `*.jks` y `*.keystore` están en `.gitignore`.

Si no hay firma propia, la versión de publicación se firma con la clave de depuración.

### Pruebas

- **En el PC** (JVM): `gradle testDebugUnitTest`. Ojo: en estas pruebas `org.json` es un sustituto que devuelve valores vacíos; lo que usa JSON se prueba en el dispositivo.
- **En el emulador o el móvil**: `gradle connectedDebugAndroidTest`.
  - `FormatosTest` abre un libro de muestra de cada formato (`app/src/androidTest/assets/muestras`).
  - `AccesibilidadTest` recorre todas las pantallas con **TalkBack activo**, pone el foco en cada elemento (TalkBack lo lee de verdad), prueba los deslizadores y pasa el [Accessibility Test Framework](https://github.com/google/Accessibility-Test-Framework-for-Android). Activa TalkBack antes de lanzarla y revisa `adb logcat` (etiquetas `Recorrido` y `ATF`).
  - Con dos dispositivos conectados, indica cuál con `ANDROID_SERIAL=emulator-5554`.
- Las muestras de prueba se guardan byte a byte (`.gitattributes`); no las abras y guardes con un editor.

### Publicar una versión

La app busca versiones en el servidor `https://xebolax.synology.me/LectorUniversal` (`version.json` y `LectorUniversal_v<versión>.apk`) y en las [releases de GitHub](https://github.com/hxebolax/LectorUniversal/releases) (la última, con el APK y el mismo `version.json` adjuntos).

1. Sube `versionCode` (en 1) y `versionName` en `app/build.gradle.kts`.
2. Añade la sección `== <versión>` con las novedades al principio de `NOVEDADES.txt` (su texto es el que muestra la app al ofrecer la actualización).
3. Si cambiaste algún lector de formatos, sube `VERSION` en `formatos/CacheContenido.kt` para que los libros se vuelvan a convertir.
4. `compilar.bat` → opción 8. Deja el APK y `version.json` en `dist\`, los copia a la carpeta sincronizada con el servidor y, si está [gh](https://cli.github.com) con la sesión iniciada, crea la release `v<versión>` en GitHub con los dos archivos y las novedades (`herramientas/publicar_actualizacion.ps1`; `-SinGitHub` para no hacerlo).

### Estructura del código

Código en Kotlin, en `app/src/main/java/com/xebolax/lector/`, con identificadores y comentarios en español:

| Paquete | Qué contiene |
|---|---|
| `modelo/` | El documento común (bloques, índice, páginas), audiolibros, frases y textos. |
| `formatos/` | Un lector por formato (`LectorEpub`, `LectorPdf`, `LectorDaisy`…), reconocimiento del formato, HTML → bloques y caché de libros convertidos. |
| `lectura/` | Pantalla de lectura, navegación por elementos y controles ajustables para TalkBack. |
| `voz/` | Lectura en voz alta (`LectorVoz`, `ServicioVoz`), voz propia de cada libro y de las noticias (`PerfilVoz`, `VozPerfilActivity`), pronunciación y exportar a audio. |
| `audio/` | Reproductor común (`ControlAudio`, `ServicioAudio` con Media3), su pantalla, el **mini reproductor** (`Sonando`), la mezcla en mono y el **ecualizador** de 10 bandas (`Ecualizador`, filtros propios dentro del reproductor, y `EcualizadorActivity`). |
| `biblioteca/`, `datos/` | Añadir archivos y carpetas; base de datos de la biblioteca, tipos de contenido y tipos propios (`TipoContenido.kt`), país del usuario (`Pais`), ajustes y actividad de cada sección para las estadísticas (`Actividad`). |
| `compartidos/` | Sección Compartidos: lo que llega de otras apps o de internet (`Compartidos`, `CompartidosActivity`). |
| `catalogo/` | Catálogos OPDS y bibliotecas web. |
| `servidor/` | Cliente de los servidores de biblioteca (API propia para apps): rutas, intérprete de respuestas, sesión y pantalla. |
| `podcast/` | Sección Podcasts (base de datos propia `podcasts.db`). |
| `rss/` | Sección Noticias (base de datos propia `rss.db`), artículo completo y sincronización. |
| `radio/` | Sección Radio: cliente de radio-browser.info, base de datos `radio.db`, reproductor en directo, grabación, despertador y `Flujos` (qué hay en una dirección y buscar el sonido en la web de una emisora). |
| `copias/` | Gestor de copias de seguridad (`CopiaSeguridad`) y su cifrado (`Cifrado`: PBKDF2 + AES-256-GCM por bloques). Las claves y contraseñas, aparte, en `datos/Secretos.kt`. |
| `ia/`, `ocr/` | Inteligencia artificial y reconocimiento de texto; descripciones de imágenes guardadas (`Descripciones`) y describir todas las de un libro (`ServicioDescribir`, `DescribirTodoActivity`). |
| `paquete/` | Paquetes .vupaq del Visor Universal de Windows: anclas portables (`Anclas`, el mismo algoritmo que el Visor), importar y exportar (`Paquete`) y su pantalla (`PaqueteActivity`). |
| `sincronizacion/`, `actualizaciones/` | Sincronización WebDAV y actualizaciones de la app (servidor propio, GitHub o una dirección personalizada). |
| `ui/` | Portada (`PortadaActivity`), Biblioteca (`BibliotecaActivity`), secciones, orden y menú lateral (`Secciones.kt`), dónde se abre la app y accesos directos del icono (`Arranque`), estadísticas, ajustes, acciones de TalkBack, foco y ayudantes comunes. |

Pruebas en `app/src/test` (JVM) y `app/src/androidTest` (dispositivo). Herramientas de Windows en `herramientas/` (preparar el entorno y publicar).

### Normas del proyecto

Todo cambio sigue dos listas de comprobación, y si chocan, gana la accesibilidad:

- **Accesibilidad** (TalkBack y baja visión): nombre en cada control, filas de una sola parada, acciones de TalkBack por zona (`ui/AccionesTalkBack.kt`), encabezados, foco que vuelve al cerrar (`ui/MemoriaFoco.kt`), espera con Cancelar (`ui/Espera.kt`), 48 dp, contraste y texto al 200 %.
- **Calidad Android** (Core app quality y Material 3): Atrás estándar, de borde a borde, nada lento en el hilo principal, audio con foco y Media3, permisos en contexto, cadenas en recursos (es y en).
- **Coherencia**: cada sección funciona igual; la Portada es el destino de inicio (Atrás desde una sección vuelve a ella y desde ella sale); Ajustes solo en el menú lateral; los textos según la sección (libro, artículo, episodio, emisora); las acciones cambian según el estado («Quitar de favoritas» si ya lo es).
- Sangría con tabuladores; finales de línea LF (los `.bat` y `.ps1`, CRLF).

### Traducir la app

Copia `app/src/main/res/values/strings.xml` y `arrays.xml` a `app/src/main/res/values-XX/` (XX = código del idioma), traduce los textos (no los nombres de las claves ni los `%1$s`) y añade el idioma a `idiomas_nombres` e `idiomas_valores` en `arrays.xml`. Para el manual, copia `assets/manual-es.html` a `assets/manual-XX.html`.

---

## Licencia

Lector Universal es software libre: puedes usarlo, estudiarlo, compartirlo y modificarlo según los términos de la [Licencia Pública General de GNU, versión 3](LICENSE) (GPL-3.0), publicada por la Free Software Foundation. Si distribuyes la app o una versión modificada, tienes que hacerlo con la misma licencia y con su código fuente.

Se distribuye con la esperanza de que sea útil, pero sin ninguna garantía; consulta la licencia para más detalles.

Copyright (C) 2026 Héctor J. Benítez Corredera

### Permiso adicional (sección 7 de la GPL)

La app usa bibliotecas de Google que no son libres: ML Kit (reconocimiento de texto, identificación del idioma, escáner de documentos e inteligencia artificial del móvil) y los servicios de Google Play de los que dependen. Como permiso adicional según la sección 7 de la GPL-3.0, el autor permite combinar Lector Universal con esas bibliotecas y distribuir el resultado, aunque sus licencias no sean compatibles con la GPL. El resto de requisitos de la GPL siguen aplicándose a todo el código de Lector Universal. Quien distribuya una versión modificada puede quitar este permiso de su versión.

## Colaborar

Las sugerencias, los avisos de errores y las mejoras son bienvenidos: abre una [incidencia](https://github.com/hxebolax/LectorUniversal/issues) o una solicitud de cambios (pull request). Antes de proponer código, lee las [normas del proyecto](#normas-del-proyecto): cada cambio tiene que seguir funcionando bien con TalkBack. Gracias a Jesús Pavón Abián por las primeras contribuciones.

## Créditos y licencias de terceros

- [AndroidX, Media3 y Material Components](https://developer.android.com/) (Apache 2.0)
- Decodificador FFmpeg para Media3 de [Jellyfin](https://github.com/jellyfin/jellyfin-androidx-media) (GPL-3.0; FFmpeg, LGPL)
- [Jsoup](https://jsoup.org/) (MIT), [CommonMark Java](https://github.com/commonmark/commonmark-java) (BSD 2), [PdfBox-Android](https://github.com/TomRoush/PdfBox-Android) (Apache 2.0)
- ML Kit (reconocimiento de texto e idioma, IA del móvil) y LiteRT-LM, de Google
- Directorio de emisoras: [radio-browser.info](https://www.radio-browser.info/), comunitario y libre
- Sonidos de marcador y nota: [Paperback](https://github.com/trypsynth/paperback), de Quin Gillespie (MIT)
- Ideas de funciones: Paperback, AntennaPod, RadioDroid, Feeder, Read You, Readrops, Capy Reader y BlindRSS (la búsqueda de podcasts en fyyd y gpodder.net, los grupos de groups.io y el registro local de fallos). Su código no se ha copiado: las secciones de Podcasts, Noticias y Radio están escritas desde cero.
- Letras [Atkinson Hyperlegible](https://www.brailleinstitute.org/freefont/) (Braille Institute), [OpenDyslexic](https://opendyslexic.org/) (Abbie Gonzalez) y [Lexend](https://www.lexend.com/), con la licencia SIL Open Font License 1.1 (sus textos van en `assets/licencias`)
- Lectura de libros braille: tablas propias escritas a partir de la signografía básica de la Comisión Braille Española; idea de Paperback
- Iconos: Material Symbols (Apache 2.0)

Las bibliotecas de terceros conservan sus propias licencias; todas las libres de esta lista son compatibles con la GPL-3.0.

---

## English summary

**Lector Universal** is an Android reader built for blind and low-vision people who use TalkBack. It opens EPUB, PDF (including scanned ones, with offline OCR), Word, OpenDocument, RTF, HTML, Markdown, FB2, Kindle, CHM, PowerPoint, Excel, comics, DAISY 2.02/3 and M4B/MP3 audiobooks; reads them aloud with any installed voice; and includes a podcast client, an RSS reader and an internet radio with 50,000+ stations from radio-browser.info, with recording and a radio alarm clock. It opens on a Home screen that gathers the most useful items from every section (in the order you choose), with statistics for all of them, and a mini player above the tabs keeps what is playing at hand in every section. It is free software under the [GNU GPL version 3](LICENSE), with an additional permission (GPL section 7) to combine it with Google's non-free ML Kit libraries. Download the APK from the [latest GitHub release](https://github.com/hxebolax/LectorUniversal/releases/latest); the app then updates itself from the author's server, from GitHub, from both or from a custom address.

Building on Windows: run `compilar.bat` (it downloads a portable JDK, Gradle, Android SDK and a TalkBack-enabled emulator into `entorno\`). Elsewhere: JDK 17 + Gradle 8.11.1 + Android SDK 35, then `gradle assembleDebug`. Tests: `gradle testDebugUnitTest` and `gradle connectedDebugAndroidTest` (run `AccesibilidadTest` with TalkBack on). The user interface is available in Spanish and English; source code identifiers and comments are in Spanish.
