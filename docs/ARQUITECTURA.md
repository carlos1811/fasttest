# Arquitectura (MVP 0.1.x)

**Autor: Carlos Rey Silva — 2026**

## Visión

```text
Claude Code
    │  fasttest run MiTest --json
    ▼
fasttest.jar  (compilado para Java 17; compila el proyecto con su propio JDK)
    ├─ lee .fasttest/project.json
    ├─ compila fuentes sucias con javac
    ├─ lanza JUnit Platform Console
    └─ imprime JSON corto (ok / failures / tiempos)
```

Maven solo interviene en `fasttest init` para resolver el classpath de test.

## Componentes

| Paquete | Rol |
|---------|-----|
| `com.fasttest.cmd` | CLI (`init` / `run` / `status`) |
| `com.fasttest.init` | Primera configuración del proyecto |
| `com.fasttest.classpath` | Classpath Maven + JAR Console |
| `com.fasttest.compile` | `javac` incremental por mtime |
| `com.fasttest.run` | Ejecución JUnit + parseo + JSON |
| `com.fasttest.project` | Estado en `.fasttest/project.json` |

## Flujo `run`

1. Cargar estado (falla si no hay `init`).
2. Comprobar hash del `pom.xml`.
3. Listar `.java` más nuevos que su `.class` en `main` y `test`.
4. Compilar con `javac` + `@argfile` (classpath largo en Windows).
5. Ejecutar `org.junit.platform.console.ConsoleLauncher`.
6. Parsear contadores y devolver `TestReport`.

## Por qué Java (y no Rust en el MVP)

- Mismo runtime que el proyecto bajo prueba.
- Distribución con `java -jar` (sin `.exe` que dispare antivirus).
- El tiempo dominante es `javac` + JUnit, no el orquestador.

## Límites conscientes

- Un módulo Maven.
- Sin grafo semántico de impacto (el usuario/Claude elige el test).
- Sin JVM persistente entre runs.
- OpenAPI/codegen: seguir usando Maven.
