---
name: fasttest
description: Ejecuta tests Java/JUnit de proyectos Maven en segundos (javac incremental + JUnit, sin Maven en el ciclo). Úsalo siempre que haya que implementar, crear, modificar, ejecutar, lanzar o comprobar tests Java (una clase, un método, un paquete o los afectados) en lugar de mvn test, ./mvnw test o mvn -Dtest=... También cuando el usuario diga harness, --project o FastTest. Run Java/JUnit tests fast instead of mvn test.
allowed-tools: Bash(java -jar "${CLAUDE_PLUGIN_ROOT}/dist/fasttest.jar" *), Bash(bash "${CLAUDE_PLUGIN_ROOT}/scripts/fasttest.sh" *), Bash("${CLAUDE_PLUGIN_ROOT}/scripts/fasttest.cmd" *)
---

# FastTest: tests Java sin Maven en el ciclo

## Flujo harness (el más habitual con Claude)

1. El **cwd** puede ser el harness (sin `pom.xml`) o el propio repo Maven.
2. Localiza el directorio Maven bajo prueba (el que tiene `pom.xml`; en multi-módulo, el módulo con los tests).
3. Ejecuta **siempre** con la herramienta **Bash** (no PowerShell): así aplica `allowed-tools` y no pide permiso extra.
4. `--project` = **ruta absoluta** de ese Maven. Si el Environment ya es ese directorio, usa esa misma ruta absoluta (no `.` relativo).

```bash
java -jar "${CLAUDE_PLUGIN_ROOT}/dist/fasttest.jar" run "NombreTest" --project "D:/ruta/absoluta/al/modulo" --json
```

Windows, si `java` &lt; 17 o no está en PATH:

```bash
"${CLAUDE_PLUGIN_ROOT}/scripts/fasttest.cmd" run "NombreTest" --project "D:/ruta/absoluta/al/modulo" --json
```

### Checklist anti-fallo (léelo antes del primer run)

| Regla | Por qué |
|-------|---------|
| Bash + `java -jar "${CLAUDE_PLUGIN_ROOT}/dist/fasttest.jar"` | El skill solo autoriza ese patrón |
| `--project` absoluto siempre | En harness el cwd ≠ Maven; sin esto falla el init |
| Nunca `cd` al proyecto ni `fasttest` a secas | No está en el PATH del plugin |
| Método: `Clase::metodo` | `#` es comentario en shell; `::` no. Parametrizados/sobrecarga → clase entera |
| Paquete: `"com.x.*"` entre comillas | Si no, el shell expande `*` |
| Glob de clase: `"FtPrueba*"` | No uses Path con `*`; FastTest expande a FQCN |
| Anidadas: `Outer$Inner` o `Outer.Inner` | Se resuelven al nombre binario |
| Siempre `--json` | Claude lee `ok` / `failures` / `location` (JSON compacto; en OK sin `raw_summary`) |
| No llames `init` a mano | `run` lo hace solo cuando hace falta |
| **Varias clases = UN solo `run`** | `run ATest BTest CTest --project … --json` → **1 JVM**. Tres `run` seguidos = 3 JVM (Spring x3; Maven gana) |

Diagnóstico:  
`java -jar "${CLAUDE_PLUGIN_ROOT}/dist/fasttest.jar" doctor --project "D:/ruta/absoluta"`

## Ciclo al implementar código

1. Escribes/editas código o test.
2. `run` de la clase de test tocada (o `Clase::metodo`).
3. Si `ok=false` → `failures[]`:
   - test: ve a `location` (`src/test/java/…:línea`)
   - `compile`: error de javac
   - `fasttest` / `junit-console`: arregla pom/args/entorno; **no** repitas el mismo comando en bucle
   - Mira también `warning` (`reinit: …`) y `version`
4. Corrige y repite.
5. Si hay que validar **varias** clases a la vez (o al cerrar con más de un test tocado), **un solo comando** con todas:
   `java -jar "${CLAUDE_PLUGIN_ROOT}/dist/fasttest.jar" run ATest BTest CTest --project "D:/ruta" --json`
6. Alternativa al cerrar:  
   `java -jar "${CLAUDE_PLUGIN_ROOT}/dist/fasttest.jar" run --affected --project "D:/ruta" --json`  
   (`tests_found: 0` = nada pendiente; también es **1 JVM** para todas las afectadas)

### Velocidad (frente a Maven)

- Mockito / suites cortas: FastTest suele ganar (sin arrancar Maven).
- Spring: el coste gordo es el contexto; **1 `run` con N clases ≈ 1 fork de surefire**. N `run` = N contextos.
- No lances un `run` por clase “para ir viendo”: agrupa.

## Motor (para interpretar)

- FastTest arranca con Java 17/21/25+. El proyecto usa un JDK ≥ `release` del pom (`javac --release`); si `JAVA_HOME` es más viejo que el pom, elige solo otro JDK instalado adecuado
- Recompila lo cambiado + dependientes; Lombok/MapStruct/OpenAPI
- Paridad surefire: `argLine`, props, env, cwd = raíz del `--project`
- Recursos desde `src/test/resources` y `src/main/resources`
- Multi-módulo: init `-pl -am`; cambio en hermano → re-init en el siguiente run
- Timeout: 4m 30s

## Cuándo sí Maven

Build completo, empaquetado, todos los módulos, o si el usuario lo pide explícitamente.

Si `${CLAUDE_PLUGIN_ROOT}` aparece literal (skill fuera del plugin):  
`java -jar <clone>/dist/fasttest.jar …`
