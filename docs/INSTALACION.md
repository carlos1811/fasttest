# Instalación de FastTest

**Autor: Carlos Rey Silva — 2026**

## 1. Requisitos previos

1. **JDK 25 o superior**  
   - Comprueba: `java -version` y `javac -version`  
   - Recomendado: variable de entorno `JAVA_HOME` apuntando al JDK (no solo al JRE).

2. **Apache Maven 3.8+** (solo para `init` y para compilar FastTest)  
   - Comprueba: `mvn -v`  
   - Si tu `%USERPROFILE%\.m2` está corrupto o con junctions raros, compila así:
     `mvn -q "-Dmaven.repo.local=C:/m2repo" package`

3. **Git** (para clonar el repo)

## 2. Compilar FastTest

```powershell
git clone <url> fasttest
cd fasttest
mvn -q package
```

Artefacto:

```text
target/fasttest-0.1.5.jar
```

## 3. Cómo invocarlo (sin .exe)

### Opción A — scripts

```powershell
.\scripts\fasttest.cmd help
.\scripts\fasttest.ps1 status --project .\fixtures\demo-java
```

Añadir al PATH de usuario (opcional):

```powershell
# Ejemplo: carpeta scripts del clone
[Environment]::SetEnvironmentVariable(
  "Path",
  $env:Path + ";D:\Desde-C\Projects\fasttest\scripts",
  "User")
```

### Opción B — java -jar

```powershell
java -jar target\fasttest-0.1.5.jar init --project C:\mi\proyecto
java -jar target\fasttest-0.1.5.jar run com.mi.MiTest --json
```

## 4. Inicializar un proyecto Java

En la raíz del proyecto Maven (donde está el `pom.xml`):

```powershell
fasttest init
```

Esto crea `.fasttest/` con:

- `classpath.txt` — deps de test (resueltas con el **`.m2` del usuario** por defecto)
- `project.json` — metadatos
- `junit-platform-console-standalone-*.jar`

Si tu `~/.m2` está corrupto o con junctions raros:

```powershell
fasttest init --isolated-m2
```

(eso sí usa `.fasttest/m2/`; también vale `FASTTEST_ISOLATED_M2=1`).

Si cambias el `pom.xml`, vuelve a ejecutar `init`.

## 5. Otro ordenador

Copia o clona el repo y ejecuta `mvn package`.  
**No** hace falta Rust, Visual Studio ni firmar binarios: solo JDK + el JAR.

## 6. Problemas frecuentes

| Síntoma | Qué hacer |
|---------|-----------|
| `no se encontró un JDK con javac` | Define `JAVA_HOME` a un JDK 25+ |
| `no se encontró Maven` | Instala Maven o define `MAVEN_HOME` |
| `pom.xml cambió` | `fasttest init` de nuevo |
| Antivirus | No hay `.exe` propio; `java -jar` y scripts `.cmd`/`.ps1` |
