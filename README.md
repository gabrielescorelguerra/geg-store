# GEG Store

Loja pessoal de APKs: lista apps cujas releases (com `.apk`) são geradas por GitHub Actions e mostra
**Baixar / Atualizar / Atualizado**, instalando com um toque.

## Configuração (uma vez)
Gere uma chave de assinatura e salve nos Secrets do repositório (Settings → Secrets → Actions):

```bash
keytool -genkeypair -keystore geg.jks -alias geg -keyalg RSA -keysize 2048 -validity 36500 -storepass SENHA -keypass SENHA -dname "CN=GEG"
gh secret set KEYSTORE_B64 < <(base64 -w0 geg.jks)
gh secret set KEYSTORE_PASSWORD -b SENHA
gh secret set KEY_ALIAS -b geg
```
Guarde o `geg.jks` em lugar seguro (não commite). Depois faça merge na `main` ou rode o workflow manualmente,
baixe `geg-store.apk` da aba **Releases** e instale uma vez; a loja se atualiza sozinha (ela está na própria lista).

## Escolher apps
No app: menu ⋮ → *Escolher apps* lista todos os seus repositórios; marque os que quer ver (a escolha fica salva no celular).

## Adicionar apps fixos
Edite `apps.json` (a loja lê da `main`, sem recompilar):
```json
{ "name": "Meu App", "repo": "usuario/meu-app", "package": "com.exemplo.meuapp" }
```

## Regras para seus apps (para "Atualizar" funcionar)
- Publique cada build como **GitHub Release** com o `.apk` anexado.
- A **tag da release = `versionName`** do app (ex.: `build-12`; um `v` na frente é ignorado). Senão, a loja usa a última tag que ela mesma instalou.
- Assine **sempre com a mesma chave**; o keystore de debug muda a cada CI e o Android recusa a atualização.
- Repositório privado: menu ⋮ → *Token do GitHub*.

Passo de release para outros repos:
```yaml
- run: gh release create "build-${{ github.run_number }}" app-release.apk --title "build-${{ github.run_number }}"
  env: { GH_TOKEN: "${{ github.token }}" }
```
