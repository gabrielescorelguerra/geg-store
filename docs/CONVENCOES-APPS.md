# Convenções para um app aparecer na GEG Store

Vale para **todo repositório de app Android** que a loja vai listar.

## Obrigatório
1. Cada build publicado vira uma **GitHub Release** com um arquivo `*.apk` em *Assets* (um *Artifact* do Actions não conta).
2. **Tag da release = `versionName` do app** (ex.: `build-12`; um `v` na frente é ignorado).
3. **Sempre a mesma chave de assinatura** (nunca o keystore de debug do CI, que muda a cada execução). Cada app pode ter sua chave, mas ela nunca pode mudar depois do primeiro APK instalado.
4. O workflow precisa de `permissions: contents: write`.

## Recomendado
- `icon.png` (~192×192) na raiz do repo: a loja usa como ícone antes de o app ser instalado.
- `CLAUDE.md` na raiz com stack, como buildar e decisões importantes.

## `build.gradle.kts` do módulo do app
```kotlin
val buildNumber = (findProperty("buildNumber") as String?)?.toIntOrNull() ?: 1
android {
    defaultConfig {
        versionCode = buildNumber
        versionName = "build-$buildNumber"
    }
    signingConfigs {
        create("fixed") {
            storeFile = System.getenv("KEYSTORE_FILE")?.let { file(it) }
            storePassword = System.getenv("KEYSTORE_PASSWORD")
            keyAlias = System.getenv("KEY_ALIAS")
            keyPassword = System.getenv("KEYSTORE_PASSWORD")
        }
    }
    buildTypes { release { signingConfig = signingConfigs.getByName("fixed") } }
}
```

## Workflow padrão (`.github/workflows/build.yml`)
Secrets necessários no repo: `KEYSTORE_B64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`.
```yaml
name: Build & Release
on:
  push:
    branches: [main]
    paths-ignore: ['**.md', 'docs/**']
  workflow_dispatch:
permissions:
  contents: write
jobs:
  build:
    runs-on: ubuntu-latest
    steps:
      - uses: actions/checkout@v4
      - uses: actions/setup-java@v4
        with: { distribution: temurin, java-version: 17 }
      - uses: gradle/actions/setup-gradle@v4
        with: { gradle-version: "8.9" }
      - name: Restaurar keystore
        env: { KEYSTORE_B64: "${{ secrets.KEYSTORE_B64 }}" }
        run: |
          test -n "$KEYSTORE_B64" || { echo "::error::KEYSTORE_B64 ausente"; exit 1; }
          echo "$KEYSTORE_B64" | base64 -d > "$RUNNER_TEMP/app.jks"
      - name: Build
        env:
          KEYSTORE_FILE: ${{ runner.temp }}/app.jks
          KEYSTORE_PASSWORD: ${{ secrets.KEYSTORE_PASSWORD }}
          KEY_ALIAS: ${{ secrets.KEY_ALIAS }}
        run: gradle :app:assembleRelease -PbuildNumber=${{ github.run_number }}
      - name: Publicar release
        env: { GH_TOKEN: "${{ github.token }}" }
        run: |
          cp app/build/outputs/apk/release/*.apk app.apk
          gh release create "build-${{ github.run_number }}" app.apk \
            --title "build-${{ github.run_number }}" --notes "Build automático"
```
Ajuste `:app` e o caminho do APK se o projeto for diferente. Projetos com Gradle wrapper podem trocar `gradle` por `./gradlew`.

## Colocar na loja
Marque o repo em *Menu ⋮ → Escolher apps* na loja, ou adicione ao `apps.json` da GEG Store:
```json
{ "name": "Meu App", "repo": "geg-labs/meu-app", "package": "com.exemplo.meuapp" }
```
Repos privados: a loja precisa do token do GitHub (menu ⋮).
