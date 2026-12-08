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
| **JDK 25+** (`JAVA_HOME`) | `javac` + `java` |
| **Maven** | Solo `fasttest init` (classpath) |
| Proyecto Java con `pom.xml` y JUnit | El proyecto bajo prueba |

No hace falta Rust ni Visual Studio para usar FastTest.

## Plugin Claude Code (marketplace)

```text
/plugin install fasttest --marketplace carlos1811/fasttest
```

O desde la shell:

```powershell
claude plugin marketplace add carlos1811/fasttest
claude plugin install fasttest@carlos-rey-fasttest
```

## Instalación rápida (motor Java)

```powershell
git clone https://github.com/carlos1811/fasttest fasttest
cd fasttest
mvn -q package
```

Añade `scripts` al PATH, o llama el script con ruta completa:

```powershell
.\scripts\fasttest.cmd init --project C:\ruta\tu-proyecto-java
.\scripts\fasttest.cmd run com.ejemplo.MiTest --project C:\ruta\tu-proyecto-java --json
```

Equivalente sin script:

```powershell
java -jar target\fasttest-0.1.5.jar run com.ejemplo.MiTest --json
```

## Comandos

| Comando | Descripción |
|---------|-------------|
| `fasttest init` | Cachea classpath Maven + JAR de JUnit Console en `.fasttest/` |
| `fasttest run <Clase>` | Compila fuentes sucias con `javac` y ejecuta el test |
| `fasttest run <Clase#metodo>` | Un solo método |
| `fasttest run … --json` | Salida compacta para Claude |
| `fasttest status` | Estado de la caché |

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

## Alcance MVP (0.1.x)

Incluido:

- Un módulo Maven
- Compilación incremental simple (fuente más nueva que `.class`)
- Un test / clase / método
- Salida JSON

Fuera de este MVP:

- JVM persistente
- OpenAPI / codegen
- Grafo de impacto avanzado
- Multi-módulo inteligente

## Principio

FastTest **no** sustituye Maven del todo. Maven sigue para dependencias, plugins y builds completos. FastTest ocupa el hueco de `mvn test` cuando Claude itera sobre un test concreto.

## Autor

**Carlos Rey Silva** · 2026

FastTest es un desarrollo original. Se agradece conservar esta atribución.
