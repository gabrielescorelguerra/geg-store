# Decisões

- **Releases do GitHub como catálogo**, sem servidor próprio: custo zero, o CI já publica ali.
- **Tag = versionName** para decidir "Atualizar" sem baixar o APK. Fallback: última tag instalada pela loja.
- **Sem AppCompat/Compose/bibliotecas**: o app é pequeno e o build precisa ser simples de depurar sem poder compilar localmente.
- **Chave de assinatura nos Secrets**, não no repo: uma versão com o `.jks` commitado foi descartada por segurança.
- **Sem `android-actions/setup-android`**: o runner já tem o SDK e a action falhou no `sdkmanager`.
- **Escolher apps no próprio app** (SharedPreferences) em vez de editar `apps.json`: o `package` é descoberto no primeiro download (`getPackageArchiveInfo`). Consequência: app instalado por outro meio aparece como "Baixar" até o primeiro download pela loja.
- **Ícones**: real se instalado; `icon.png` do repo; letra colorida como último recurso.
- **Uma sessão do Claude por repo**, com `CLAUDE.md` como memória. Opus para planejar/problemas difíceis, Sonnet para execução.
