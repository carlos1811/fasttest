---
name: fasttest
description: Ejecutar tests Java con FastTest (java -jar) en lugar de Maven. Usar cuando haya que comprobar un test JUnit recién creado o modificado.
---

# FastTest — tests Java sin Maven

Cuando crees o modifiques un test JUnit y debas comprobar si pasa:

1. Si el proyecto no está inicializado: `fasttest init` (una vez; usa Maven solo aquí).
2. Ejecuta **solo el test** afectado:

```powershell
fasttest run NombreCompletoDelTest --json
```

o método:

```powershell
fasttest run NombreCompletoDelTest#nombreMetodo --json
```

Si `fasttest` no está en PATH:

```powershell
java -jar <ruta>\fasttest\target\fasttest-0.1.0.jar run NombreCompletoDelTest --json
```

3. Lee el JSON: `ok`, `failures[].message`, `raw_summary`.
4. Corrige el código o el test y vuelve a lanzar FastTest.
5. **No** uses `mvn test` / `mvn clean test` para este ciclo (logs enormes y más lento).

## Cuándo sí usar Maven

- Cambió `pom.xml` → `fasttest init` de nuevo.
- Codegen / OpenAPI / plugins que FastTest no cubre.
- Build completo del artefacto.
