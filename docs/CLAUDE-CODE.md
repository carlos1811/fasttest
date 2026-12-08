# FastTest + Claude Code

**Autor: Carlos Rey Silva — 2026**

## Objetivo

Que Claude, al crear o modificar un test, lo ejecute **sin** `mvn test` y reciba un resultado corto.

## Instalar desde marketplace

```text
/plugin install fasttest --marketplace carlos1811/fasttest
```

```powershell
claude plugin marketplace add carlos1811/fasttest
claude plugin install fasttest@carlos-rey-fasttest
```

## Cargar el plugin (sesión local)

```powershell
claude --plugin-dir D:\Desde-C\Projects\fasttest
```

(Ajusta la ruta a tu clone.)

## Skill

`skills/fasttest/SKILL.md` indica a Claude:

1. Preferir `fasttest run … --json`
2. No volcar logs de Maven al contexto
3. Usar `init` solo cuando haga falta

## Patrón de uso recomendado

```text
1. Editar código / crear test
2. fasttest run com.paquete.MiTest --json
3. Si ok=false → leer failures / raw_summary → corregir
4. Repetir desde 2
```

## Integración futura (MCP)

Se puede exponer una tool MCP fina que delegue en:

```text
java -jar fasttest-0.1.0.jar run <target> --json
```

En 0.1.0 basta con Bash/PowerShell + el skill.
