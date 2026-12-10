# Smoke / portabilidad

**Autor: Carlos Rey Silva — 2026**

Antes de publicar el plugin, comprobar que FastTest funciona **fuera** del directorio del repo (como un harness o Claude en otro proyecto).

## Requisitos en cualquier PC

| Requisito | Notas |
|-----------|--------|
| Java 17+ para arrancar + JDK ≥ release del pom con `javac` | `JAVA_HOME` o JDK instalado en ruta habitual |
| Maven (`mvnw` del proyecto, `MAVEN_HOME`, PATH o `FASTTEST_MVN`) | Solo para `init` |
| `dist/fasttest.jar` | Viene en el plugin; no hace falta `mvn package` para usarlo |

## Test automático (Windows)

Desde el clone de FastTest:

```powershell
.\scripts\smoke-harness.ps1
```

Simula un cwd temporal (harness), llama:

- `init --project <fixtures/demo-java>`
- `run … --project … --json`
- `run` **sin init previo y con target limpio** (auto init) sobre:
  - `fixtures/demo-openapi`: codegen OpenAPI en `generate-sources`
  - `fixtures/demo-lombok`: Lombok + MapStruct en `annotationProcessorPaths`, release 17, `mvnw`
  - `fixtures/demo-surefire`: JUnit 6, `argLine` con agente de Mockito, `@{prop}` con varios
    `--add-opens`/`--add-exports` (troceados, no un solo argv), `systemPropertyVariables`,
    `environmentVariables` y lectura de ficheros relativos a la raíz del proyecto
  - Auditoría argLine: `scripts/audit-argline.ps1` (unit + JVM @argfile + caché legacy ~950 chars)
  - `fixtures/demo-multi/app`: módulo de un reactor que depende de `core` sin instalar
- `run --affected` tras un build limpio (debe ejecutar 0 tests)

y imprime un informe JSON (`ok`, `openapi_ok`, `lombok_ok`, `surefire_ok`, `affected_ok`, `multi_ok`, `java_release`, `maven_repo`, errores).

Exit code `0` = listo; `1` = no publicar aún.

## Checklist manual (Claude / otro proyecto)

1. Abre Claude Code **en el proyecto bajo prueba** (o en el harness).
2. Plugin FastTest habilitado.
3. Pide: “ejecuta el test X con FastTest en JSON”.
4. Debe usar `--project` si el cwd no es la raíz Maven.
5. Debe leer `ok` / `failures` del JSON, no logs de Maven.

## Fallos típicos

| Síntoma | Causa |
|---------|--------|
| `no se encontró Maven` | ni `mvnw` en el proyecto, ni `MAVEN_HOME`, ni `mvn` en PATH |
| `classpath vacío` | deps no resueltas; `mvn dependency:resolve` en el proyecto |
| busca pom del harness | falta `--project` |
| no encuentra `fasttest` | usar `java -jar …/dist/fasttest.jar` o `scripts/fasttest.*` |
| `package …model does not exist` (OpenAPI) | caché de antes de 0.1.5; cualquier `run` regenera. Si persiste, el pom no genera nada: `mvn -q generate-sources` |
| `El generador OpenAPI no encuentra el contrato` | `<inputSpec>` mal; ruta relativa al pom del proyecto |
| `Maven no encuentra un artefacto` | contrato publicado solo en local: `mvn install` en su repo |
| `es un pom agregador` | `--project` apunta a la raíz multi-módulo; usa el módulo con tests |
| cualquier otro problema de entorno | `fasttest doctor --project <ruta>` |

## Publicar una versión

1. Sube la versión en `pom.xml` y `.claude-plugin/plugin.json`.
2. `mvn -q package` (copia el JAR a `dist/fasttest.jar`) y `.\scripts\smoke-harness.ps1`.
3. Commit (incluido `dist/fasttest.jar`), tag `vX.Y.Z` y push del tag: el workflow
   `.github/workflows/release.yml` comprueba que tag, pom, plugin y JAR coinciden y crea la release.
