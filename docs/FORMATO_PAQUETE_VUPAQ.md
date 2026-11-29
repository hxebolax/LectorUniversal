# Paquetes `.vupaq`: especificación y trabajo para Lector Universal (Android)

> **Estado en Lector Universal para Android:** implementado desde la versión 1.0.14 (paquete
> `app/src/main/java/com/xebolax/lector/paquete/`). Este documento es la especificación del formato,
> escrita para el Visor Universal de Windows (repositorio hxebolax/VisorUniversal). Decisiones tomadas
> en Android donde la especificación lo dejaba abierto:
>
> - Un resaltado que cruza varios párrafos se guarda como un subrayado por párrafo, todos con el mismo
>   `grupo` (columna de `subrayados`); al exportar sale como un solo `resaltado`, con el texto entero.
> - Las etiquetas de un resaltado: la primera va a `categoria` y el resto a la columna `etiquetas` (JSON).
>   Los marcadores también guardan sus etiquetas, para que vuelvan a salir al exportar.
> - Pronunciación: en Android una regla normal es siempre de palabra completa. Una regla del paquete con
>   `"palabra": false` se guarda como expresión regular literal (`\Q…\E`) y vuelve a exportarse como
>   `"palabra": false`. Una expresión regular de verdad se exporta con la clave extra `"regex": true`
>   (el Visor la ignora).
> - `correcciones.json` se guarda tal cual en la columna `libros.correcciones` y vuelve a salir al exportar.
> - Las anclas propias de Android van en `"lector"` (`bloque`, `caracter`, `bloque_fin`, `caracter_fin`)
>   y solo se usan tal cual si el paquete lo hizo Lector Universal con el mismo texto (`huella_texto`).


**Para quién es esto.** Para la IA (o la persona) que mantiene **Lector Universal para Android**
(`E:\Antigravity\ePubViewer-Android`, paquete `com.xebolax.lector`). El Visor Universal para
Windows exporta e importa desde la versión **1.4.0** un paquete que junta un documento con
**todo** lo que se ha hecho en él. Este documento explica el formato byte a byte y lista lo que
hay que hacer en la app de Android para que:

1. al importar un `.vupaq` hecho en Windows, el libro quede en el teléfono **exactamente** como
   estaba: por dónde se iba, marcadores, notas, resaltados con sus etiquetas, **descripciones de
   imágenes ya hechas con IA** (que no hay que volver a pedir), pronunciación;
2. y al revés: que Android exporte un `.vupaq` que el Visor Universal importe igual de bien.

La implementación de referencia está en el repositorio del Visor Universal:
`src/nucleo/paquete.py` (formato, anclas y mezcla), `src/interfaz/dialogos/paquete.py` (ventanas)
y `pruebas/test_paquete.py` (casos que tiene que cumplir cualquier implementación). Junto a este
documento hay un paquete de ejemplo real: `adjuntos/ejemplo_vencejo.vupaq`.

Normas del proyecto Android que siguen valiendo (de su `README.md`): la accesibilidad gana a todo
(TalkBack, 48 dp, texto al 200 %), nada lento en el hilo principal, cadenas en recursos (`es` y
`en`), sangría con tabuladores y LF, y una sección nueva en `NOVEDADES.txt`.

---

## 1. Qué es un `.vupaq`

Un **ZIP** normal (como un EPUB), con nombres en UTF-8:

```
mimetype                      ← el PRIMERO y SIN COMPRIMIR (ZIP_STORED)
paquete.json                  ← el manifiesto
LEEME.txt                     ← explicación para humanos (se puede ignorar)
documento/<nombre original>   ← el archivo del libro tal cual, byte a byte
documento/<carpeta>/...       ← o una carpeta entera (libros DAISY)
datos/lectura.json            ← posición, progreso, historial, tiempo leído
datos/anotaciones.json        ← marcadores, notas y resaltados
datos/descripciones.json      ← descripciones de imágenes (IA)
datos/pronunciacion.json      ← reglas de pronunciación del libro
datos/correcciones.json       ← correcciones de estructura de un PDF (propio del Visor)
```

- **Extensión:** `.vupaq`
- **Tipo MIME:** `application/vnd.xebolax.vupaq+zip` (es el contenido exacto de `mimetype`,
  sin salto de línea).
- **Todo es opcional salvo `mimetype` y `paquete.json`.** Un paquete puede no traer el documento
  (solo datos, para quien ya tiene el libro) o no traer alguna parte. Lo que no venga **no se
  toca** al importar. Lo que una app no entienda (por ejemplo `correcciones.json` en Android)
  **se ignora sin error**.
- Todos los JSON van en UTF-8, sin BOM. Las claves desconocidas se ignoran (compatibilidad hacia
  delante).

### 1.1 `paquete.json` (manifiesto)

```json
{
 "formato": "vupaq",
 "version": 1,
 "creado_por": {"aplicacion": "Visor Universal", "version": "1.4.0", "plataforma": "windows"},
 "fecha": "2026-11-29T12:30:05+0100",
 "documento": {
  "nombre": "La rueda del tiempo - Robert Jordan.epub",
  "tipo": "epub",
  "carpeta": false,
  "titulo": "La rueda del tiempo",
  "autor": "Robert Jordan",
  "idioma": "es",
  "archivo": "documento/La rueda del tiempo - Robert Jordan.epub",
  "tamano": 21076544,
  "sha256": "9f2c…64 hex…"
 },
 "texto": {"caracteres": 28886508, "huella_texto": "sha256 del texto convertido por quien exporta"},
 "ficha": {"titulo": "…", "autor": "…", "idioma": "es", "editorial": "…", "fecha": "…",
           "identificador": "urn:isbn:…", "descripcion": "sinopsis…", "coleccion": "Fantasía"},
 "partes": {
  "documento": "documento/La rueda del tiempo - Robert Jordan.epub",
  "lectura": "datos/lectura.json",
  "anotaciones": "datos/anotaciones.json",
  "descripciones": "datos/descripciones.json",
  "pronunciacion": "datos/pronunciacion.json",
  "correcciones": "datos/correcciones.json"
 }
}
```

Reglas:

- `formato` **debe** ser `"vupaq"`. Si no, no es un paquete.
- `version` es la versión del **formato** (no de la app). Hoy `1`. Si llega un número **mayor**
  que el que entiende la app, se rechaza con un aviso claro («El paquete es de una versión más
  nueva del formato; actualiza la aplicación»). Si es igual o menor, se lee.
- `partes` dice qué trae y dónde. Si una parte no está en `partes`, no se importa.
- `documento.sha256` y `documento.tamano` van **siempre que el original sea un archivo**, aunque el
  documento no viaje dentro: sirven para reconocer el libro en el destino.
- `documento.carpeta = true` y `archivo` acabado en `/` → es una carpeta (DAISY); se extrae el
  árbol entero.
- `texto.huella_texto` es el SHA-256 (hex, minúsculas) del texto completo **tal como lo convierte
  la app que exporta**. Solo sirve a esa misma app para saber si sus posiciones guardadas valen tal
  cual. Android tiene su propio texto, así que en la práctica no coincidirá: **no lo uséis para
  decidir nada salvo para vuestras propias posiciones** (ver § 2).
- `fecha` en ISO 8601 con zona.

### 1.2 Las anclas: cómo se dice «dónde» de forma que lo entiendan las dos apps

Es la pieza central. **Cada programa convierte el libro a texto de manera distinta**: el Visor usa
un desplazamiento de carácter en un único texto; Android usa `t:<bloque>:<carácter>` sobre su
`Documento.bloques`. Ninguna posición numérica es transportable. Por eso cada sitio del libro va con
**varias formas de encontrarlo**, de la más exacta a la más aproximada (es el mismo planteamiento que
los selectores del W3C Web Annotation Data Model):

```json
"ancla": {
 "porcentaje": 12.3456,
 "visor": {"inicio": 1234567, "fin": 1234612},
 "lector": {"bloque": 812, "caracter": 40, "bloque_fin": 812, "caracter_fin": 85},
 "seccion": {"ruta": "OEBPS/Text/capitulo03.xhtml", "indice": 3, "desplazamiento": 2105,
             "titulo": "Capítulo 3"},
 "cita": {
  "exacto": "el texto exacto resaltado (hasta 600 caracteres)",
  "antes": "las 48 letras de justo antes",
  "despues": "las 48 letras de justo después"
 }
}
```

| Campo | Lo escribe | Para qué |
|---|---|---|
| `porcentaje` | todos | Último recurso: 0–100 sobre la longitud del texto. |
| `visor` | Visor Universal | Desplazamiento de carácter en el texto del Visor. Solo lo usa el Visor si `huella_texto` coincide. |
| `lector` | **Android (nuevo)** | `bloque` y `caracter` de `modelo/Posicion.kt`. Solo lo usa Android si el paquete lo hizo Android con el mismo texto (ver § 2). El Visor lo ignora. |
| `seccion.ruta` | todos | Ruta **dentro del archivo** del capítulo (en un EPUB, la ruta del XHTML dentro del ZIP). Acota la búsqueda al capítulo correcto. |
| `seccion.indice`, `desplazamiento`, `titulo` | Visor | Información extra; no imprescindible. |
| `cita.exacto` | todos | El trozo exacto. Vacío en un marcador de punto (sin selección). |
| `cita.antes` / `cita.despues` | todos | 48 caracteres de contexto a cada lado. |

**Una app que exporta** rellena al menos `porcentaje`, `cita` y, si el formato tiene capítulos,
`seccion.ruta`; y su posición propia (`visor` o `lector`).

### 1.3 Algoritmo para encontrar un ancla (obligatorio implementarlo igual)

Entrada: el texto del documento en la app que importa (para Android, la concatenación de los
bloques; ver § 3.3), y el ancla. Salida: `(inicio, fin)` en ese texto y **cómo** se ha encontrado.

1. **Posición propia.** Si el ancla trae vuestra posición (`lector` en Android) **y** el paquete lo
   hizo vuestra misma app con el mismo texto, usadla tal cual. Fin.
2. **Por el texto exacto** (si `cita.exacto` no está vacío):
   1. Buscar primero **dentro del capítulo** cuya ruta sea `seccion.ruta`; si no aparece ahí, en
      todo el libro.
   2. Primero búsqueda literal. Si no aparece, búsqueda **con espacios flexibles**: partir
      `exacto` por espacios en blanco, escapar cada palabra y unirlas con `\s+` (regex). Así se
      encuentra aunque una app ponga un salto de línea donde la otra pone un espacio.
   3. Si aparece varias veces, quedarse con la que más se parece por **contexto**: puntuar cada
      candidata con (letras coincidentes leyendo hacia atrás entre el texto de antes de la
      candidata y `cita.antes`) + (letras coincidentes leyendo hacia delante entre el texto de
      después y `cita.despues`), normalizando espacios en las dos partes. A igualdad, la más
      cercana a `porcentaje`.
   4. Resultado: `como = "texto"`.
3. **Por el contexto** (marcadores de punto, o si el exacto no aparece): buscar, por este orden,
   `antes + despues`, luego `despues` solo, luego `antes` solo (cada uno solo si tiene al menos 12
   caracteres que no sean espacios), con la misma búsqueda de los pasos 2.1–2.3. El punto es el
   final de `antes` (o el principio de `despues` si se buscó solo eso). Si `despues` empieza por una
   letra y en vuestro texto hay espacios en ese punto, avanzar el punto sobre ellos. `como =
   "contexto"`.
4. **Por el porcentaje.** `inicio = fin = longitud * porcentaje / 100`, llevado al principio de su
   línea/bloque. `como = "porcentaje"`.

Contad cuántas anotaciones han caído en «porcentaje» (y cuántos resaltados en «contexto») y
decidlo al terminar: «3 anotaciones no estaban en el mismo sitio exacto y se han colocado por su
texto o por el porcentaje». Nunca se descarta una anotación por no encontrarla.

Los casos de prueba de referencia están en `pruebas/test_paquete.py`
(`test_las_anotaciones_se_encuentran_aunque_cambie_el_texto`): conviene portarlos tal cual a
pruebas unitarias de Kotlin.

### 1.4 `datos/lectura.json`

```json
{
 "posicion": { …ancla… },
 "progreso": 12.35,
 "historial": [ {…ancla…}, {…ancla…} ],
 "indice_historial": 4,
 "lectura": {"segundos": 221.79, "caracteres": 381, "segundos_ritmo": 18.09},
 "actualizado": 1795939452.347
}
```

- `posicion`: dónde se iba. Al importar se aplica **si el usuario lo deja marcado** («Llevar el
  cursor a donde iba el paquete», marcado por omisión).
- `progreso`: 0–100, ya calculado (útil para la lista de la biblioteca antes de abrir el libro).
- `historial`: la pila de «volver atrás» (Alt+Izquierda en Windows). Opcional en Android.
- `lectura`: tiempo leído, para estadísticas. Se aplica solo si el libro no tenía ya datos.
- `actualizado`: segundos Unix de la última modificación.

### 1.5 `datos/anotaciones.json`

```json
{
 "anotaciones": [
  {"tipo": "marcador", "nota": "", "fragmento": "texto corto para la lista", "etiquetas": [],
   "ancla": { … }},
  {"tipo": "nota", "nota": "Mirar esto en la enciclopedia", "fragmento": "…", "etiquetas": ["dudas"],
   "ancla": { … }},
  {"tipo": "resaltado", "nota": "", "fragmento": "pasaje resaltado", "etiquetas": ["aves", "examen"],
   "ancla": { … , "cita": {"exacto": "pasaje resaltado", …}}}
 ]
}
```

- `tipo`: `marcador` (un punto), `nota` (un punto con texto escrito), `resaltado` (un tramo;
  puede llevar nota además).
- `fragmento`: texto que se enseña en la lista; si falta, sacarlo del texto en el sitio encontrado.
- `etiquetas`: temas libres, en minúsculas o como las escribiera el usuario.
- **Mezcla al importar:** se **suman** a las que ya hubiera; una anotación cuyo `(inicio, fin, nota)`
  coincida con una existente no se duplica. Importar el mismo paquete dos veces no cambia nada.

### 1.6 `datos/descripciones.json`

```json
{
 "imagenes": [
  {
   "referencia": "OEBPS/Images/mapa1.jpg",
   "sha256": "e3b0c4…",
   "tamano": 161234,
   "ancla": { …dónde aparece la imagen por primera vez… },
   "descripcion": {
    "texto": "Mapa en blanco y negro de las Tierras del Oeste…",
    "prompt": "General (cualquier documento)",
    "modelo": "IA local del programa (gemma-4-E2B-it-uncensored-v1.i1-Q4_K_S)",
    "fecha": "2026-11-28 18:42",
    "datos": "Año\tVentas\n2020\t12\n2021\t15",
    "datos_titulo": "Ventas por año",
    "datos_unidades": "miles de euros",
    "datos_nota": "…",
    "datos_fiabilidad": "alta",
    "datos_por_que": "los valores están escritos sobre cada barra"
   }
  }
 ]
}
```

- **La imagen se identifica por `referencia`**: su ruta **dentro del archivo del libro** (en un
  EPUB, la ruta dentro del ZIP, sin `/` inicial, con `/` como separador, ya resuelta respecto al
  capítulo). Es la **misma convención** que ya usa Android en `Documento.imagenes: Map<Int,
  String>` (bloque → «OEBPS/img/a.jpg»). Si en Android alguna ruta sale relativa (`../img/a.jpg`),
  hay que normalizarla igual antes de buscarla.
- `sha256` y `tamano` son de los **bytes de la imagen**: segunda forma de reconocerla si la ruta no
  coincide (por ejemplo, un libro reempaquetado). Opcionales.
- `datos*` solo aparecen si la descripción trae la tabla de un gráfico (filas con `\n`, celdas con
  `\t`). Todo lo que no sea `texto` es opcional.
- **Mezcla al importar:** si ya hay descripción para esa imagen, solo se sustituye si la del
  paquete tiene `fecha` posterior (comparación de texto `AAAA-MM-DD HH:MM`).

### 1.7 `datos/pronunciacion.json`

```json
{"reglas": [{"buscar": "Rand al'Thor", "decir": "rand al zor", "palabra": true, "mayusculas": false}]}
```

- `palabra`: solo palabra completa. `mayusculas`: distingue mayúsculas.
- Corresponde a la tabla `pronunciacion` de Android: `buscar` → `buscar`, `decir` → `reemplazar`,
  `palabra`/`mayusculas` → sus columnas, `regex = false`, `activo = true`, `libro = <id del libro>`.
- **Mezcla:** se juntan; una regla con el mismo `(buscar, decir)` no se repite.

### 1.8 `datos/correcciones.json` (propio del Visor)

Correcciones de estructura de un PDF sin etiquetar, atadas al SHA-256 del archivo (`huella`).
**Android puede ignorarlo**, pero si exporta un paquete a partir de uno importado debería
**conservarlo tal cual** (copiar el archivo sin tocarlo) para que no se pierda en el viaje de vuelta.

---

## 2. Qué hay que hacer en Lector Universal (Android)

### 2.1 Reconocer el archivo (manifiesto)

En `app/src/main/AndroidManifest.xml`, en `.compartidos.CompartidosActivity`, añadir filtros
**VIEW** (esquemas `content` y `file`):

- `mimeType="application/vnd.xebolax.vupaq+zip"`.
- Como casi ningún gestor conoce ese tipo, también `application/octet-stream` y
  `application/zip` con `host="*"` y `pathPattern` para la extensión, repetido para los casos con
  puntos en el nombre (la limitación conocida de `pathPattern`):
  `.*\\.vupaq`, `.*\\..*\\.vupaq`, `.*\\..*\\..*\\.vupaq`, `.*\\..*\\..*\\..*\\.vupaq`.
- **SEND** con `application/*` ya existe: comprobar el nombre (`.vupaq`) o leer los primeros bytes
  (`PK…` y luego `mimetype` con el MIME) para desviarlo al importador.

**Reconocerlo por el contenido, no solo por el nombre:** abrir como ZIP, leer `mimetype` (o
directamente `paquete.json`) y comprobar `formato == "vupaq"`. Un `.vupaq` renombrado a `.zip`
debe importarse igual; un ZIP cualquiera **no** debe tratarse como paquete.

### 2.2 Datos nuevos en `BaseDatos.kt` (subir `VERSION` a 4)

1. **Tabla nueva `descripciones_imagen`** (hoy las descripciones no se guardan):

   | columna | tipo | nota |
   |---|---|---|
   | `id` | INTEGER PK | |
   | `libro` | INTEGER | FK a `libros.id`, ON DELETE CASCADE |
   | `referencia` | TEXT | ruta de la imagen dentro del libro |
   | `sha256` | TEXT | de los bytes de la imagen, puede ser NULL |
   | `texto` | TEXT | la descripción |
   | `prompt`, `modelo`, `fecha` | TEXT | procedencia |
   | `datos`, `datos_titulo`, `datos_unidades`, `datos_nota`, `datos_fiabilidad`, `datos_por_que` | TEXT | tabla de un gráfico, opcional |

   Índice único `(libro, referencia)`. Añadirla también a `TABLAS_COPIA` para que entre en la
   copia `.lucopia`.

2. **Guardar las descripciones que se hagan en Android.** Hoy `LectorActivity.describirImagen`
   solo enseña la respuesta. Hay que guardarla en `descripciones_imagen` (con `referencia` =
   `Documento.imagenes[bloque]`, `modelo` = nombre del proveedor y modelo, `prompt`, `fecha` en
   `AAAA-MM-DD HH:MM`) y, al llegar a una imagen ya descrita, **ofrecer la guardada** sin volver a
   pedirla (y una acción para pedir otra). Esto es lo que hace que «ya lo hice con IA en Windows»
   sirva en el teléfono.
3. **Leer la descripción guardada con TalkBack**: el bloque de imagen debe anunciar «Imagen:
   <descripción>» (o la descripción como `contentDescription`/acción de TalkBack), igual que el
   Visor lee «la descripción guardada al llegar a una imagen».
4. **Etiquetas en los subrayados.** Hoy `subrayados` tiene una sola `categoria`. Los paquetes traen
   una lista de etiquetas. Opción mínima: guardar la primera etiqueta en `categoria` y el resto en
   una columna nueva `etiquetas` (TEXT con JSON). Opción buena: columna `etiquetas` y que
   `categoria` siga siendo la de siempre. **No perderlas**: al volver a exportar tienen que salir.
5. **Notas en los subrayados**: si un `resaltado` trae `nota`, hace falta dónde guardarla
   (columna `nota` en `subrayados`).

### 2.3 Importar (`biblioteca/Importador.kt` o un `paquete/ImportadorPaquete.kt` nuevo)

Todo **fuera del hilo principal** (corrutina en `Dispatchers.IO`), con la espera accesible de
`ui/Espera.kt` y botón Cancelar.

1. Abrir el ZIP desde el `Uri` (SAF) con `ZipInputStream`/`ZipFile` sobre una copia temporal en
   `cacheDir` (un `content://` no siempre permite acceso aleatorio).
2. Leer y validar `paquete.json` (§ 1.1). Si `version > 1`: aviso y salir.
3. Enseñar un **resumen accesible** (título, autor, quién y cuándo lo hizo, qué partes trae) y
   casillas (una por parte presente, todas marcadas) + «Llevar a donde iba el paquete». Cada
   casilla de 48 dp, con su texto, y foco inicial en el resumen. Botones «Importar» y «Cancelar».
4. **Documento:**
   - Si trae documento: buscar si ya existe un libro con el mismo **`sha256`** (calcularlo de los
     archivos de la biblioteca con el mismo `tamano`; guardar el resultado en una columna nueva
     `sha256` de `libros` para no repetirlo). Si existe, usar ese libro. Si no, copiar
     `documento/<nombre>` a `filesDir/biblioteca/` (como hace `anadirExternoNuevo`), **comprobando
     el SHA-256** al terminar (si no coincide: «El documento del paquete está dañado»), y darlo de
     alta con `anadirLibro`. Si ya hay un archivo distinto con ese nombre, guardar como
     `nombre (2).epub`, nunca pisar.
   - Si no trae documento: buscar el libro por `sha256` (y si no hay, por `nombre|tamano`, la clave
     que ya usa `Sincronizador.kt`). Si no está, pedir al usuario que lo elija con SAF.
   - Carpetas DAISY (`carpeta: true`): extraer el árbol en `filesDir/biblioteca/<nombre>/`
     **comprobando que ningún nombre se sale de la carpeta** (zip slip: rechazar entradas con `..`
     o absolutas).
5. **Convertir el libro con vuestro propio lector** (`formatos/Lector*.kt`) para tener
   `Documento.bloques`, y montar el **texto plano de referencia** para buscar las anclas (§ 3.3).
6. **Aplicar las partes** con las reglas de mezcla de § 1.4–1.7, buscando cada ancla con el
   algoritmo de § 1.3 y convirtiendo el desplazamiento encontrado a `t:<bloque>:<carácter>`:
   - `lectura.posicion` → `libros.posicion` (y `progreso`).
   - anotaciones `marcador`/`nota` → tabla `marcadores` (`posicion`, `extracto` = `fragmento`,
     `nota`, `lugar` = título del capítulo de `seccion.titulo` si viene, `creado` = ahora).
   - anotaciones `resaltado` → tabla `subrayados` (`bloque`, `inicio`, `fin` dentro del bloque,
     `texto`, etiquetas, nota). **Un resaltado que cruce varios bloques** se guarda como un
     subrayado por bloque, o se recorta al primero; decidirlo y documentarlo, pero el texto
     completo tiene que poder volver a exportarse.
   - `pronunciacion` → tabla `pronunciacion`.
   - `descripciones` → `descripciones_imagen`.
   - `ficha.coleccion` → colección del libro (crearla si no existe) si el libro no tenía ninguna.
7. Abrir el libro en la posición importada y anunciar el resumen: «Paquete importado: 3
   marcadores, 2 notas, 5 pasajes resaltados, 208 descripciones de imágenes, 4 reglas de
   pronunciación».

### 2.4 Exportar (`paquete/ExportadorPaquete.kt` nuevo)

Desde el menú del lector y desde la ficha del libro: «Exportar un paquete con todo (.vupaq)».

1. Ventana con las mismas casillas (documento, por dónde vas, marcadores/notas/resaltados,
   descripciones, pronunciación), todas marcadas, cada una con el recuento («12 marcadores…»).
2. Guardar con `ACTION_CREATE_DOCUMENT` (`application/vnd.xebolax.vupaq+zip`, nombre
   `<título>.vupaq`) y también ofrecer **Compartir** (`ACTION_SEND` con `FileProvider`), que es
   como se manda al ordenador.
3. Escribir el ZIP: **`mimetype` primero y `STORED`** (en Java hay que poner `method = STORED`,
   `size`, `compressedSize` y `crc` del `ZipEntry` a mano), después el resto con `DEFLATED`.
4. `paquete.json` con `"creado_por": {"aplicacion": "Lector Universal", "version": "<versionName>",
   "plataforma": "android"}`, `documento.sha256` y `tamano` siempre que sea un archivo, y
   `texto.huella_texto` = SHA-256 de **vuestro** texto plano de referencia.
5. Cada ancla con `porcentaje`, `cita` (exacto ≤ 600 caracteres, 48 de contexto a cada lado
   sacados del texto plano de referencia), `seccion.ruta` (la ruta del XHTML del capítulo en un
   EPUB) y `lector` con vuestra posición (`bloque`, `caracter` y, en los tramos, `bloque_fin`,
   `caracter_fin`).
6. Si el libro llegó con un `correcciones.json`, volver a meterlo sin tocarlo.

### 2.5 Accesibilidad de las pantallas nuevas (TalkBack)

- Resumen del paquete como texto legible por párrafos (un dato por línea), con
  `accessibilityHeading` en el título de la pantalla.
- Casillas con su texto completo como nombre accesible, estado anunciado.
- Durante la importación: `ui/Espera.kt` con progreso («Copiando el documento», «Colocando las
  anotaciones: 120 de 340»), anunciado con región viva educada, y Cancelar.
- Al terminar, el resumen se anuncia **una vez** (no en bucle) y el foco vuelve a donde estaba
  (`ui/MemoriaFoco.kt`).
- Errores en lenguaje llano y con qué hacer: «Este archivo no es un paquete», «El paquete es de una
  versión más nueva», «El documento está dañado».

---

## 3. Detalles que conviene no descubrir a golpes

### 3.1 Rutas dentro del EPUB

`referencia` y `seccion.ruta` son rutas **dentro del ZIP del EPUB**, normalizadas: sin `./`, sin
`../`, con `/`, sin `/` inicial y con los `%20` ya decodificados (`OEBPS/Images/mapa 1.jpg`).
Comparad siempre después de normalizar las dos.

### 3.2 Texto de contexto y Unicode

- El contexto se corta por **caracteres** (puntos de código), no por bytes ni por unidades UTF-16.
  En Kotlin cuidado con `String.substring` y los emojis/pares sustitutos: usad
  `codePointCount`/`offsetByCodePoints` o trabajad con `IntArray` de puntos de código si el libro
  tiene caracteres fuera del plano básico.
- Comparad el contexto con los espacios **normalizados** (cualquier secuencia de espacios, saltos y
  tabuladores cuenta como un espacio), como se hace en el algoritmo.

### 3.3 El «texto plano de referencia» de Android

Para buscar anclas hace falta un único texto: concatenar el texto de cada bloque de
`Documento.bloques` separados por `\n`, y guardar en una tabla el desplazamiento de inicio de cada
bloque. Así un desplazamiento encontrado se convierte a `t:<bloque>:<carácter>` con una búsqueda
binaria, y al exportar se hace lo contrario. Las imágenes y las tablas cuentan como bloques con el
texto que enseñáis («[Imagen: …]»); da igual cuál sea mientras se use **el mismo** al exportar y al
importar.

### 3.4 Rendimiento

Un libro como *La rueda del tiempo* son 28,9 millones de caracteres y puede llevar cientos de
anotaciones y 200 descripciones. La búsqueda literal con `indexOf` acotada al capítulo es
instantánea; la regex flexible solo se usa cuando la literal falla. No reconstruyáis el texto plano
por cada anotación: una vez por importación.

### 3.5 Lo que el Visor hace hoy al importar, para comparar resultados

| Situación | Resultado en el Visor |
|---|---|
| Mismo paquete importado dos veces | No duplica nada |
| El documento ya existe con la misma huella | Lo reutiliza, no lo copia otra vez |
| Hay otro archivo con el mismo nombre | Guarda `nombre (2).ext` |
| Descripción local más reciente que la del paquete | Se queda la local |
| Anotación que no se encuentra | Se coloca por porcentaje y se cuenta en el resumen |
| Paquete sin documento | Los datos se aplican al documento abierto |
| `version` del formato mayor que 1 | Se rechaza con aviso |

---

## 4. Lista de comprobación para dar por terminado el trabajo en Android

- [ ] Abrir desde el gestor de archivos un `.vupaq` (y uno renombrado a `.zip`) lanza el importador.
- [ ] `adjuntos/ejemplo_vencejo.vupaq` se importa con: posición, 1 marcador, 1 nota, 1 resaltado
      con la etiqueta «aves», 1 regla de pronunciación y 1 descripción de imagen.
- [ ] Un paquete exportado por el Visor de *La rueda del tiempo* con 208 descripciones: al llegar a
      cada imagen en Android, TalkBack lee la descripción hecha en Windows, sin llamar a la IA.
- [ ] Las anotaciones caen en el mismo pasaje que en Windows (comprobar 10 al azar).
- [ ] Exportar desde Android ese mismo libro e importarlo en el Visor: todo vuelve a su sitio y las
      descripciones hechas en el teléfono aparecen en Windows.
- [ ] Importar dos veces no duplica; la copia `.lucopia` incluye la tabla `descripciones_imagen`.
- [ ] Pruebas unitarias del algoritmo de anclas (portadas de `pruebas/test_paquete.py`).
- [ ] TalkBack: todo el recorrido sin vista, con Switch Access y con fuente al 200 %.
- [ ] Sección nueva en `NOVEDADES.txt` y cadenas en `es` y `en`.
