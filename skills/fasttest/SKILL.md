---
name: fasttest
description: Ejecuta tests Java/JUnit de proyectos Maven en segundos (javac incremental + JUnit, sin Maven en el ciclo). Úsalo siempre que haya que ejecutar, lanzar o comprobar tests Java (una clase, un método, un paquete o los afectados por tus cambios) en lugar de mvn test, ./mvnw test o mvn -Dtest=... Run Java/JUnit tests fast instead of mvn test.
allowed-tools: Bash(java -jar "${CLAUDE_PLUGIN_ROOT}/dist/fasttest.jar" *), Bash(bash "${CLAUDE_PLUGIN_ROOT}/scripts/fasttest.sh" *)
---

# FastTest: tests Java sin Maven en el ciclo

## Comando

El JAR viene dentro del plugin. Úsalo **siempre** con esta forma exacta (ruta entre comillas, sin `cd` previo):

```bash
java -jar "${CLAUDE_PLUGIN_ROOT}/dist/fasttest.jar" run <objetivo>... --project "<raíz Maven absoluta>" --json
```

- **No** escribas `fasttest` a secas ni hagas `cd` al proyecto: pasa siempre `--project` con la ruta absoluta del directorio que tiene el `pom.xml` (en multi-módulo, el módulo con los tests).
- Objetivos (varios en el mismo `run`, una sola JVM): `com.x.FooTest`, `FooTest` (nombre simple), `FooTest#metodo`, `"com.x.billing.*"` (paquete). Todos los tests del módulo: el paquete raíz, p.ej. `"com.x.*"`.
- `run` hace `init` solo cuando hace falta (primera vez, cambio de `pom.xml`/contrato/módulo hermano, `mvn clean`): esa vez tarda unos segundos más y aparece `auto init: …` en `warning`. No hace falta lanzar `init` antes.
- Si `java` no existe o es < 17 (`UnsupportedClassVersionError`): `bash "${CLAUDE_PLUGIN_ROOT}/scripts/fasttest.sh" run …` (usa `JAVA_HOME`).
- Problemas de entorno (JDK, Maven, caché): `java -jar "${CLAUDE_PLUGIN_ROOT}/dist/fasttest.jar" doctor --project "<ruta>"`.

## Ciclo

1. Tras crear o editar un test o el código que prueba, ejecuta esa clase (o método).
2. Si `ok=false`, lee `failures[]`:
   - Fallo de test: `message`, `location` (`src/test/java/…/FooTest.java:42`) y `trace` recortada al código del proyecto. Ve directo a `location`.
   - `display_name=compile`: error de `javac` en el código.
   - `display_name=fasttest`: fallo de herramienta/Maven (pom, contrato, `.m2`). El mensaje trae una pista: **arregla la causa**, no repitas el mismo `run` en bucle.
3. Corrige y repite.
4. Antes de dar la tarea por terminada:
   `java -jar "${CLAUDE_PLUGIN_ROOT}/dist/fasttest.jar" run --affected --project "<ruta>" --json`
   ejecuta los tests cambiados y los que usan clases cambiadas desde el último `--affected` en verde. `tests_found: 0` = nada pendiente.

## Qué hace el motor (para interpretar resultados)

- Elige el JDK según el `pom.xml` (FastTest solo necesita Java 17+ para arrancar) y compila con `javac --release`.
- Recompila lo cambiado y las clases que dependen de ello; Lombok/MapStruct y código generado (OpenAPI, JAXB) incluidos.
- La JVM de tests replica surefire: `argLine` (agente de Mockito…), `systemPropertyVariables`, `environmentVariables` y cwd = raíz del proyecto.
- **No edites código generado** (`target/generated-sources`): cambia el contrato `.yaml` o el pom y vuelve a lanzar `run`.
- Multi-módulo: los módulos de los que depende entran ya compilados por Maven en el `init`; si cambias uno, el siguiente `run` lo recompila solo.
- Timeout de un `run`: 4m 30s.

## Cuándo sí usar Maven

- Build completo, empaquetado o ejecutar los tests de todos los módulos a la vez.
- Si el usuario pide Maven explícitamente.

Si `${CLAUDE_PLUGIN_ROOT}` aparece literal (skill copiado fuera del plugin): `java -jar <clone de FastTest>/dist/fasttest.jar …`.
