---
name: fasttest
description: Ejecutar tests Java con FastTest (java -jar) en lugar de Maven. Usar cuando haya que comprobar un test JUnit recién creado o modificado.
---

# FastTest — tests Java sin Maven

Autor: **Carlos Rey Silva** (2026).

Cuando crees o modifiques un test JUnit y debas comprobar si pasa:

1. Si el proyecto no está inicializado: `fasttest init` (una vez; usa Maven solo aquí).
   Reutiliza el `.m2` del usuario; solo `--isolated-m2` si ese repo falla.
2. FastTest usa el JDK de `fasttest init` (`.fasttest/project.json`), no el `JAVA_HOME` de Claude.
3. `javac` recibe `--release` del `pom.xml` (guardado en init).
4. Un `run` se corta solo a los **4m 30s** (compilar + tests).
5. Si hay `.class` de otro JDK (p.ej. 21 en un proyecto 25), FastTest los borra y recompila.
6. Si el main cambió, recompila también el test pedido aunque no se haya tocado.
7. Ejecuta **solo el test** afectado:

```powershell
fasttest run NombreCompletoDelTest --json
```

8. Lee el JSON: si `ok=false`, mira siempre `failures[]` (incluye fallos de `javac` con `displayName=compile`).
9. Corrige y vuelve a lanzar FastTest.
10. **No** uses `mvn test` para este ciclo.

## Cuándo sí usar Maven

- Cambió `pom.xml` → `fasttest init` de nuevo.
- Codegen / OpenAPI / plugins.
- Build completo.
