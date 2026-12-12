# GEG Store — contexto para o Claude

Loja pessoal de APKs para Android. Lista apps cujas **GitHub Releases** têm um `.apk` anexado e mostra
**Baixar / Atualizar / Atualizado**. Uso pessoal do dono (Gabriel), repositório público.

## Stack
- App Android em **Kotlin**, sem Compose e sem AppCompat: `Activity` + `ListView` com views montadas em código.
  Única dependência: `androidx.core` (FileProvider). minSdk 24, targetSdk/compileSdk 34.
- Build: Gradle (AGP 8.5.2, Kotlin 1.9.24), JDK 17. Não há Gradle wrapper; o CI usa `gradle/actions/setup-gradle` com Gradle 8.9.
- Tudo está em `app/src/main/java/com/geg/store/MainActivity.kt`. Cores e tema em `res/values*/` (há versão `-night`). As cores seguem os tokens do design "A · Laboratório" (`docs/DESIGN.md`): `fundo`, `superficie`, `texto`, `texto_2`, `primaria`, `erro`, etc. (hífen vira `_`). Redesign em andamento por fatias; a ordem e o estado estão no DESIGN.md.

## Como funciona
- Tela: sem ActionBar (tema `NoActionBar`, barra de status transparente). Cabeçalho em gradiente (`cabecalho_inicio`→`cabecalho_fim`) com título e menu ⋮ (`PopupMenu`: Buscar novidades, Escolher apps, Ajustes); a `ListView` começa abaixo da barra e os cartões sobrepõem 40 dp do gradiente.
- Lista de apps: `apps.json` na `main` (lido via raw.githubusercontent, com cópia embutida em `app/src/main/assets/apps.json` como fallback) **mais** os repos que o usuário marca em *Menu ⋮ → Escolher apps* (guardado em SharedPreferences).
- Para cada app: `GET /repos/{repo}/releases`, pega a release mais recente não-draft com asset `.apk`.
- Estado = instalado? (`PackageManager`) + comparação da **tag da release** com o `versionName` instalado. Se o `versionName` não bate com a tag, usa a última tag que a própria loja instalou (confirmada por `lastUpdateTime`).
- O `package` de apps escolhidos na lista é descoberto com `getPackageArchiveInfo` no primeiro download.
- Cartão do app (80 dp, raio 20; escuro sem sombra e com borda a 6%): ícone 52, nome, 2ª linha = tamanho do APK (`asset.size`, ex. `4,2 MB`) e botão de **132 dp fixos**. Estados: Carregando (esqueleto), Baixar, Atualizar, Atualizado, Baixando (`64% · 2,7 de 4,2 MB`, barra e **Cancelar**) e Erro (⚠ ao lado do tamanho + **Repetir**). Qualquer falha (API, download, APK inválido) vira o estado Erro; a mensagem curta fica em `errors[repo]` (`describe()`, catálogo do DESIGN.md) e será mostrada no cartão expandido. Cancelar marca o repo em `canceled`, e a thread de download aborta no próximo bloco lido. Tocar no cartão o **expande no lugar** (um por vez, guardado em `expanded`; sem animação ainda): seta ⌄/⌃ ao lado do tamanho, divisor e detalhes de dev em fonte monoespaçada (repositório, pacote, instalada + há quanto tempo, release + data de publicação, arquivo + tamanho), caixa *Notas da release* (corpo da release, 3 linhas) e chips **GitHub** (`html_url` da release), **Copiar link** (URL do APK) e **Desinstalar** (`ACTION_DELETE`, só se instalado). No Erro expandido aparece o bloco *Último erro* (mensagem, URL, hora, nº de tentativas e **Copiar erro**; contexto em `errMeta`). `Release` agora também guarda nome do arquivo, `published_at`, `body` e `html_url`. Ícones de interface (`Glyph`) e barra (`BarView`) são views próprias no fim do `MainActivity.kt`.
- **Filtros e busca** (cabeçalho): chips rolando para o lado — Todos / Atualizações / Em dia / Não instalados / Com erro, com contagem; chips com contagem 0 somem (exceto Todos) e, se o filtro ativo zera, volta para Todos. `cat(app)` dá a categoria exclusiva (`err` > `load` > `upd`/`ok`/`new`); o `Adapter` recalcula a lista visível (`shown`) em `notifyDataSetChanged()` (filtro `filter` + busca `query` por nome ou repo, sem acento/caixa) e atualiza os chips. A lupa na barra troca a barra por um campo (voltar/✕); sem resultado aparece um atalho para *Escolher apps*. Com o chip Atualizações ativo, a 1ª linha da lista é a faixa **Atualizar tudo** ("N atualizações disponíveis", 68 dp, botão de 147 dp, como no Figma 4A.2; o chip ativo mostra ✓ e em *Todos* a ordem é atualizações → erros → em dia → não instalados): baixa e abre o instalador de **um app por vez** (fila `queue`, que segue em `onResume`; Cancelar esvazia a fila, erro pula para o próximo).
- **Escolher apps** (menu ⋮ → `pickApps()`, também troca o conteúdo da `MainActivity`; `inPicker` + `showMain()`): barra com voltar e recarregar, busca por nome do repo, chips de dono (Todos + `OWNERS`) e uma `ListView` com os grupos **Na loja** (repos do `apps.json` com cadeado — `fixed`, não dá para desmarcar — e os marcados) e **Outros repositórios**. Cada linha mostra dono + "APK em build-N" / "sem release com APK" e um interruptor; o `apkInfo` vem de `releases` (apps já carregados) ou de `repoTag`, buscado sob demanda só para linhas que aparecem (`fetchRepoTag`, para poupar o limite da API). Ligar/desligar usa `setSelected()`: grava `selected` nas prefs e adiciona/remove o app da lista na hora, sem `reload()`. A lista de repos vem de `loadRepoList()` (com token: `user/repos`; sem token: repos públicos dos `OWNERS`). O rodapé *Adicionar repositório por endereço* aceita `dono/repo` ou URL do GitHub (inclusive de donos fora de `OWNERS`; o repo entra em `selected`).
- **Ajustes** (menu ⋮): `showSettings()` troca o conteúdo da própria `MainActivity` (sem segunda Activity; `inSettings` + `onBackPressed`/seta voltam com `showMain()`). Tem **GitHub** (token: status "Configurado · termina em …XXXX", botões Alterar/Limpar; Alterar abre um diálogo só para digitar) e **Aparência** (tema Sistema/Claro/Escuro, pref `theme` = `system|light|dark`). O tema forçado é aplicado em `attachBaseContext` sobrescrevendo `uiMode` da configuração (assim `values-night` continua valendo sem AppCompat) e `recreate()` ao trocar; a tela de Ajustes é restaurada após o `recreate`.
- Download com redirects manuais; o token do GitHub (Ajustes) só é enviado para `api.github.com`. Instalação via `ACTION_VIEW` + FileProvider.
- Ícone: app instalado → ícone real; senão `icon.png` na raiz do repo (ou campo `icon` do `apps.json`); senão letra colorida.

## Build e release (CI)
- `.github/workflows/build.yml` dispara só em **push na `main`** e em `workflow_dispatch`; ignora mudanças só em `*.md`/`docs/`.
- Gera `geg-store.apk` e publica a release `build-N` (N = `github.run_number`). O app recebe `versionCode = N` e `versionName = "build-N"`, por isso **tag = versionName**.
- Assinatura via **GitHub Secrets**: `KEYSTORE_B64` (jks em base64), `KEYSTORE_PASSWORD`, `KEY_ALIAS`. O mesmo valor de senha vale para store e key. **Nunca commitar o `.jks`**. Perder a chave = não dá mais para atualizar por cima.
- O runner `ubuntu-latest` já traz o Android SDK; não usar `android-actions/setup-android` (falhou no sdkmanager).

## Regras ao mexer aqui
- Mantenha tudo em views programáticas; não adicionar bibliotecas sem necessidade.
- Não há como compilar no ambiente do Claude (sem Android SDK); a validação é o build do GitHub Actions. Sempre peça/leia o log do Actions em vez de presumir que compila.
- O repo agora é **`geg-labs/geg-store`** (migrado de `gabrielescorelguerra/geg-store`). `APPS_URL` e o repo da loja no `apps.json` já apontam para o novo endereço; `OWNERS` em `MainActivity.kt` lista os donos que aparecem em *Escolher apps* (`geg-labs` e `gabrielescorelguerra`). Ver `docs/MIGRACAO-GEG-LABS.md`.
- Commits e pushes: só na `main` quando o usuário pedir; não abrir PR sem pedido.

## Documentos
- `docs/CONVENCOES-APPS.md` — o que cada repo de app precisa para aparecer na loja (workflow padrão incluso).
- `docs/MIGRACAO-GEG-LABS.md` — checklist da mudança para a organização.
- `docs/DECISOES.md` — por que as coisas são como são.
- `README.md` — configuração inicial (chave de assinatura) para humanos.
