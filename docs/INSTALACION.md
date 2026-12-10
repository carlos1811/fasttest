# Instalación de FastTest

**Autor: Carlos Rey Silva — 2026**

## 1. Requisitos previos

1. **Java 17 o superior para arrancar FastTest** (el JAR está compilado para 17).

2. **El JDK que pida el proyecto** (`maven.compiler.release` del pom, p.ej. 25)  
   - FastTest lo busca en este orden: `FASTTEST_JAVA_HOME`, `JAVA_HOME`, el JDK que lo ejecuta y
     los JDK instalados en rutas habituales (Program Files, `~/.jdks`, `/usr/lib/jvm`, SDKMAN, macOS).
   - Si `JAVA_HOME` es más antiguo que el release del pom, elige el JDK instalado más cercano que lo cumpla.

3. **Apache Maven 3.8+** (solo para `init` y para compilar FastTest)  
   - Orden: `FASTTEST_MVN`, `mvnw` del proyecto (o de un pom padre), `MAVEN_HOME`/`M2_HOME`, `mvn` del PATH
     y, por último, un Maven ya descargado por cualquier wrapper en `~/.m2/wrapper/dists`.
   - Comprueba: `mvn -v`  
   - Si tu `%USERPROFILE%\.m2` está corrupto o con junctions raros, compila así:
     `mvn -q "-Dmaven.repo.local=C:/m2repo" package`

4. **Git** (para clonar el repo)

## 2. Compilar FastTest

```powershell
git clone <url> fasttest
cd fasttest
mvn -q package
```

Artefacto: `target/fasttest-0.2.0.jar`, que `package` copia también a `dist/fasttest.jar` (el que usa el plugin).

## 2b. Plugin en un harness + Claude

Escenario: el directorio donde abres Claude es el **harness**; el código Maven está en otra ruta.

```powershell
cd D:\ruta\al\harness
claude plugin marketplace add carlos1811/fasttest
claude plugin install fasttest@crs-fasttest --scope project   # o sin --scope = usuario
claude   # o abre la sesión en ese directorio
```

En la conversación: “implementa X y ejecuta los tests con FastTest”.  
Claude debe usar el JAR del plugin y `--project` con la ruta **absoluta** del módulo Maven (donde está el `pom.xml` de los tests). El skill del plugin lo exige; no hace falta clonar FastTest en el harness.

Si el harness **sí** tiene `pom.xml` (el propio repo es Maven), `--project` sigue siendo la ruta absoluta de ese directorio (la del Environment / working directory).

## 3. Cómo invocarlo (sin .exe)

### Opción A — scripts

```powershell
.\scripts\fasttest.cmd help
.\scripts\fasttest.ps1 status --project .\fixtures\demo-java
```

Añadir al PATH de usuario (opcional):

```powershell
# Ejemplo: carpeta scripts del clone
[Environment]::SetEnvironmentVariable(
  "Path",
  $env:Path + ";D:\Desde-C\Projects\fasttest\scripts",
  "User")
```

### Opción B — java -jar

```powershell
java -jar target\fasttest-0.2.0.jar init --project C:\mi\proyecto
java -jar target\fasttest-0.2.0.jar run com.mi.MiTest --json
```

## 4. Inicializar un proyecto Java

En la raíz del proyecto Maven (donde está el `pom.xml`):

```powershell
fasttest init
```

Esto crea `.fasttest/` con:

- `classpath.txt` — deps de test (resueltas con el **`.m2` del usuario** por defecto)
- `project.json` — metadatos
- `junit-platform-console-standalone-*.jar` — de la misma versión que la JUnit Platform del proyecto
  (JUnit 5.x → 1.x, JUnit 6 → 6.x), vía Maven (respeta `settings.xml`, mirrors y proxy; solo si eso
  falla se descarga directamente de Maven Central)
- Configuración de surefire guardada en `project.json`: `argLine` resuelto (incluidos
  `${settings.localRepository}` y `@{grupo:artefacto:jar}` de `dependency:properties`),
  `systemPropertyVariables` y `environmentVariables`
- `effective-pom.xml` y `processorpath.txt` — `annotationProcessorPaths` del `maven-compiler-plugin`
  (Lombok, MapStruct…) que luego se pasan a `javac` con `-processorpath`

Si tu `~/.m2` está corrupto o con junctions raros:

```powershell
fasttest init --isolated-m2
```

(eso sí usa `.fasttest/m2/`; también vale `FASTTEST_ISOLATED_M2=1`).

Si cambias el `pom.xml`, el siguiente `run` rehace `init` solo.

En un proyecto multi-módulo, ejecuta `init`/`run` con `--project` apuntando al **módulo** con los
tests. FastTest detecta la raíz del reactor y lanza Maven desde ahí con `-pl <módulo> -am compile`,
así que los módulos de los que depende no necesitan `mvn install`.

`fasttest doctor` muestra qué JDK, Maven, reactor y caché usaría FastTest, sin lanzar Maven.

### Velocidad del init

`init` suele hacer **una sola** llamada a Maven (unos 5 s en un proyecto pequeño):

- JUnit Console y los procesadores sin dependencias (Lombok, MapStruct…) se toman del repo Maven
  local si ya están descargados; solo si falta algo hay una segunda llamada a Maven.
- Ese Maven corto arranca con `-XX:TieredStopAtLevel=1 -XX:+UseSerialGC` (~25% menos), salvo que
  `MAVEN_OPTS` o `.mvn/jvm.config` ya fijen JIT o GC. Desactivar: `FASTTEST_QUICK_MAVEN=0`.
  En multi-módulo no se aplica, porque ahí Maven compila los módulos hermanos.
- Con [mvnd](https://github.com/apache/maven-mvnd) instalado, `FASTTEST_MVN=<ruta a mvnd>` debería
  reutilizar un Maven ya caliente entre inits (no probado con FastTest).

## 5. Otro ordenador

Copia o clona el repo y ejecuta `mvn package`.  
**No** hace falta Rust, Visual Studio ni firmar binarios: solo JDK + el JAR.

## 6. Problemas frecuentes

| Síntoma | Qué hacer |
|---------|-----------|
| No sabes qué falla | `fasttest doctor --project <ruta>` |
| `es un pom agregador` | `--project` apunta a la raíz multi-módulo: usa el módulo con tests |
| `UnsupportedClassVersionError` al arrancar | El `java` del PATH es anterior a 17: usa `JAVA_HOME` o los scripts |
| `el pom.xml pide Java N pero el JDK encontrado…` | Instala un JDK N+ o define `FASTTEST_JAVA_HOME` |
| `no se encontró Maven` | Añade `mvnw` al proyecto, define `MAVEN_HOME` o `FASTTEST_MVN` |
| `mvnw` falla con "fail to move MAVEN_HOME" o `NoSuchFileException` en `~/.m2/wrapper` | Esa carpeta no es escribible (p.ej. enlace roto): define `MAVEN_USER_HOME` a otra carpeta |
| `OutputDirectoryCreator not available` / `unaligned versions` | Caché de FastTest < 0.2.0: cualquier `run` la rehace con la consola alineada |
| `argLine de surefire: se ignora …` en warnings | Ese placeholder solo existe durante un build Maven (p.ej. JaCoCo); el resto del argLine sí se aplica |
| Lombok/MapStruct: faltan getters o `*MapperImpl` | Declara los procesadores en `annotationProcessorPaths` y relanza `run` (re-init solo) |
| `pom.xml cambió` | `fasttest init` de nuevo |
| Antivirus | No hay `.exe` propio; `java -jar` y scripts `.cmd`/`.ps1` |
