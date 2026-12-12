# Migração para a organização `geg-labs`

Status: repo transferido para `geg-labs/geg-store`. Pendente: conferir secrets, permissões do Actions e instalar o build novo (itens abaixo sem `[x]`).

Transferência: Settings → General → Danger Zone → *Transfer ownership* (feita pelo dono, o Claude não consegue).

## Depois de transferir
- [ ] Os 3 secrets continuam em Settings → Secrets → Actions: `KEYSTORE_B64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`. Se não, recadastrar (mesmo `.jks`!).
- [ ] Settings → Actions → General → *Workflow permissions* = Read and write (a organização pode ter política mais restrita).
- [x] Atualizado em `MainActivity.kt`: `APPS_URL` aponta para `geg-labs` e `OWNERS` aceita `geg-labs` e `gabrielescorelguerra`.
- [x] `repo` da própria loja atualizado em `apps.json` e em `app/src/main/assets/apps.json`.
- [x] Links em README/docs revisados.
- [ ] Rodar o build na `main` e instalar a nova versão por cima (a chave é a mesma, então "Atualizar" funciona).
- [ ] Os redirects do GitHub cobrem links antigos, mas não dependa deles.

## Sessões do Claude
O acesso de uma sessão fica preso ao repo onde ela começou e a conversa não é transferida. Em uma sessão nova, o contexto vem do `CLAUDE.md` e de `docs/`. Mantenha-os atualizados.

## Outros repos de app
Seguir `docs/CONVENCOES-APPS.md`. Secrets de organização (Settings da org → Secrets) permitem compartilhar `KEYSTORE_*` entre repos, se quiser usar a mesma chave em todos.
