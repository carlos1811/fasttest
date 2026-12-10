# FastTest

**Autor: Carlos Rey Silva — 2026**

Motor de ejecución rápida de tests **Java / JUnit 5–6**, pensado para **Claude Code**.

Proyecto original de Carlos Rey Silva. Si reutilizas o copias este trabajo, mantén la atribución al autor.

Objetivo del ciclo *crear/cambiar un test → ver si pasa*:

- **No usar Maven** en cada iteración (solo en `init`)
- Devolver un **JSON corto** (menos tokens)
- Sin `.exe` propio: se ejecuta con `java -jar` (+ scripts `.cmd` / `.ps1`)

## Requisitos

| Requisito | Para qué |
|-----------|----------|
| **Java 17+** para arrancar FastTest | El JAR está compilado para 17 |
| **JDK del proyecto** (el `release` del pom, p.ej. 25) | `FASTTEST_JAVA_HOME`, `JAVA_HOME` o cualquier JDK instalado ≥ release |
| **Maven** (`mvnw` del proyecto, `MAVEN_HOME`, PATH o `FASTTEST_MVN`) | Solo `fasttest init` (classpath, codegen, procesadores, JUnit Console) |
| Proyecto Java con `pom.xml` y JUnit | El proyecto bajo prueba |

No hace falta Rust ni Visual Studio para usar FastTest.

## Plugin Claude Code (marketplace)

Dentro de Claude Code:

```text
/plugin marketplace add carlos1811/fasttest
/plugin install fasttest@crs-fasttest
```

O desde la shell:

```powershell
claude plugin marketplace add carlos1811/fasttest
claude plugin install fasttest@crs-fasttest
```

Actualizar a una versión nueva:

```powershell
claude plugin marketplace update crs-fasttest
claude plugin update fasttest@crs-fasttest
```

El plugin incluye `dist/fasttest.jar` (no hace falta compilar ni tener Maven en el PATH para usarlo).
Claude lo usa solo cuando hay que ejecutar tests Java: el skill le da permiso para ese comando
(sin pedir aprobación en cada run) y le indica pasar `--project` con la raíz Maven.  
Comprobar portabilidad: `.\scripts\smoke-harness.ps1` (ver [docs/SMOKE.md](docs/SMOKE.md)).

### Uso desde un harness (cwd ≠ repo Maven)

1. Instala el plugin (arriba). Puede ser a nivel usuario o solo en el harness:
   `claude plugin install fasttest@crs-fasttest --scope project` (desde la carpeta del harness).
2. Abre Claude **en el harness**.
3. Pide implementar / ejecutar tests con FastTest. Claude debe lanzar (vía Bash):

```text
java -jar "${CLAUDE_PLUGIN_ROOT}/dist/fasttest.jar" run "MiTest" --project "D:/ruta/absoluta/del/modulo" --json
```

`--project` es la raíz del `pom.xml` bajo prueba (módulo con tests), no el harness.  
Método: `Clase::metodo`. Paquete: `"com.x.*"`. Si fallara el entorno: `… doctor --project "…"`.

Si antes tenías `fasttest@carlos-rey-fasttest`, desinstálalo y vuelve a instalar `fasttest@crs-fasttest`.

## Instalación rápida (motor Java)

```powershell
git clone https://github.com/carlos1811/fasttest fasttest
cd fasttest
# opcional si regeneras el JAR (lo copia a dist\fasttest.jar):
mvn -q package
```

Añade `scripts` al PATH, o llama el script con ruta completa:

```powershell
.\scripts\fasttest.cmd init --project C:\ruta\tu-proyecto-java
.\scripts\fasttest.cmd run com.ejemplo.MiTest --project C:\ruta\tu-proyecto-java --json
```

Equivalente sin script:

```powershell
java -jar dist\fasttest.jar run com.ejemplo.MiTest --json
```

## Comandos

| Comando | Descripción |
|---------|-------------|
| `fasttest init` | Cachea classpath Maven + JAR de JUnit Console en `.fasttest/` |
| `fasttest run <Clase>` | Compila fuentes sucias con `javac` y ejecuta el test (FQCN o nombre simple) |
| `fasttest run <Clase#metodo>` | Un solo método |
| `fasttest run A B "com.x.*"` | Varias clases y/o un paquete en una sola JVM |
| `fasttest run --affected` | Tests cambiados y los que usan clases main cambiadas desde el último `--affected` en verde |
| `fasttest run … --json` | Salida compacta para Claude |
| `fasttest status` | Estado de la caché |
| `fasttest doctor` | Diagnóstico de JDK, Maven, reactor y caché (sin lanzar Maven) |

Multi-módulo: `--project` apunta al módulo con tests; `init` usa la raíz del reactor con `-pl <módulo> -am`, así que los módulos hermanos no necesitan `mvn install`.

### Ejemplo JSON

```json
{
  "ok": true,
  "target": "com.example.demo.CalculatorTest",
  "tests_found": 2,
  "tests_succeeded": 2,
  "tests_failed": 0,
  "duration_ms": 900,
  "compile_ms": 0,
  "failures": []
}
```

Un fallo de test trae la línea exacta y una traza recortada a frames del proyecto:

```json
{
  "display_name": "com.example.greet.GreetingServiceTest#welcomesByName",
  "message": "AssertionFailedError: expected: <Hola, Ada!> but was: <Adios, Ada!>",
  "location": "src/test/java/com/example/greet/GreetingServiceTest.java:17",
  "trace": "org.opentest4j.AssertionFailedError: ...\nat com.example.greet.GreetingServiceTest.welcomesByName(GreetingServiceTest.java:17)"
}
```

## Flujo con Claude Code

1. Claude crea o edita un test.
2. Ejecuta `fasttest run … --json` (no `mvn test`).
3. Lee `ok` / `failures` / `raw_summary`.
4. Corrige y repite.

Plugin mínimo: carpeta `.claude-plugin/` + skill `skills/fasttest/SKILL.md`.

```text
claude --plugin-dir <ruta-a-este-repo>
```

## Demo incluida

```powershell
mvn -q package
.\scripts\fasttest.cmd init --project .\fixtures\demo-java
.\scripts\fasttest.cmd run com.example.demo.CalculatorTest --project .\fixtures\demo-java --json
```

## Documentación

- [Instalación](docs/INSTALACION.md)
- [Arquitectura](docs/ARQUITECTURA.md)
- [Uso con Claude Code](docs/CLAUDE-CODE.md)
- [Roadmap](docs/ROADMAP.md)

## Notas 0.1.1

- `raw_summary` corto, sin ANSI ni avisos `stty` / deprecated.
- `compile_skipped` + aviso si `compiled_files` va vacío (bytecode al día).
- `java_home` / `java_version` en el JSON (alinea con Maven para Mockito/JDK 25).
- `init` sigue usando Maven **una vez**; el ciclo `run` no.

## Alcance (0.2.x)

Incluido:

- Proyectos Maven de un módulo y módulos de un reactor (`-pl -am`)
- Compilación incremental con dependientes directos, Lombok/MapStruct y código generado (OpenAPI…)
- Clases, métodos, paquetes y `--affected` en una sola JVM
- Paridad con surefire (`argLine`, propiedades, entorno, cwd)
- Salida JSON con fallos localizados

Fuera de alcance por ahora:

- JVM persistente: medido en 0.2.0, el arranque de la JVM de tests más el launcher cuesta ~1,3 s
  por run; un daemon lo ahorraría a costa de aislamiento (estado estático, agentes, entorno por run).
- Gradle

## Principio

FastTest **no** sustituye Maven del todo. Maven sigue para dependencias, plugins y builds completos. FastTest ocupa el hueco de `mvn test` cuando Claude itera sobre un test concreto.

## Autor

**Carlos Rey Silva** · 2026

FastTest es un desarrollo original. Se agradece conservar esta atribución.
