# Roadmap

**Autor: Carlos Rey Silva — 2026**

## 0.1.x — MVP (actual)

- [x] CLI Java: `init` / `run` / `status`
- [x] Classpath cacheado (Maven solo en init)
- [x] Compilación incremental simple (`javac`)
- [x] `javac --release` desde el pom (+ recompile del test pedido si main dirty)
- [x] Fallos de `javac` en el mismo JSON (`failures[compile]`)
- [x] JUnit Platform Console
- [x] Salida `--json`
- [x] Scripts `.cmd` / `.ps1` / `.sh` + `dist/fasttest.jar` para plugin
- [x] Skill con harness / `--project`
- [x] Smoke harness (`scripts/smoke-harness.ps1`)
- [x] Fixture demo + docs + skill Claude Code

## 0.2.0 — Proyectos reales y más cómodo para Claude

- [x] Arranca con Java 17+; JDK del proyecto según el pom
- [x] `mvnw` del proyecto; JUnit Console vía Maven (settings.xml) y alineada con JUnit 5/6
- [x] Annotation processors (Lombok, MapStruct) en `javac`
- [x] Paridad con surefire (`argLine`, propiedades, entorno, cwd)
- [x] Recompilación de dependientes directos
- [x] Fallos por test desde el XML de JUnit (`location`, `trace`)
- [x] Varias clases / paquete en un `run`; nombre simple sin FQCN
- [x] `run --affected`
- [x] Multi-módulo (`-pl` / reactor)
- [x] `fasttest doctor`; salida de texto en ASCII
- [x] Release de GitHub con el JAR (tag `v*`)
- [ ] Tool MCP opcional

## 0.3.0 — Velocidad

Medido en 0.2.0 (`demo-java`, compilación al día): ~0,6 s FastTest, ~1,3 s arranque JVM de tests +
launcher, ~0,4 s tests. AppCDS no sirve (no admite directorios en el classpath).

- [ ] JVM residente + ClassLoader por generación (solo si el aislamiento compensa)
- [ ] Métricas comparativas vs `mvn test`

## Más adelante

- [ ] Gradle
- [ ] Invalidación fina de classpath

## Fuera de alcance cercano

- Sustituir Maven en OpenAPI/codegen
- Reescritura completa del grafo tipo JDT (usar spring-symbolic / jdtls si hace falta)
