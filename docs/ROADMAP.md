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
- [x] Scripts `.cmd` / `.ps1` (sin `.exe`)
- [x] Fixture demo + docs + skill Claude Code

## 0.2.0 — Más cómodo para Claude

- [ ] `run --changed` (tests tocados por git / mtime)
- [ ] Detección de clase simple sin FQCN
- [ ] Tope duro al tamaño de `raw_summary`
- [ ] Tool MCP opcional

## 0.3.0 — Velocidad

- [ ] JVM residente + ClassLoader por generación
- [ ] Reutilización de proceso agente
- [ ] Métricas comparativas vs `mvn test`

## 0.4.0 — Proyectos reales

- [ ] Multi-módulo (`-pl` / reactor)
- [ ] Annotation processors (Lombok, MapStruct) en `javac`
- [ ] Invalidación fina de classpath

## Fuera de alcance cercano

- Sustituir Maven en OpenAPI/codegen
- Reescritura completa del grafo tipo JDT (usar spring-symbolic / jdtls si hace falta)
