# Design da GEG Store

Arquivo Figma: https://www.figma.com/design/NhnU3tu6YZyTlazm0kmcAF
- Página **GEG Store · Final (A)**: componentes e telas da direção escolhida.
- Página **Direções**: as 3 propostas iniciais (A · Laboratório, B · Terminal, C · Bento) e os ícones de app.

Este documento descreve o design proposto. Implementação em andamento, por fatias (cores, cabeçalho, cartão, cartão expandido, Ajustes com token + tema, chips/busca/Atualizar tudo e Escolher apps já feitos; o resto do documento ainda é só proposta); ver "Implementação" no fim e o CLAUDE.md.

## Direção escolhida: A · Laboratório
Puxa direto do logo da geg-labs: cabeçalho com gradiente verde e padrão orgânico, cartões brancos (ou escuros)
flutuando por cima do cabeçalho, botões em pílula. Lista de apps (não grade), menu ⋮ no topo.

Decisões tomadas com o dono:
- **Lista**, um cartão por app.
- **2ª linha do cartão = só o tamanho do APK** (ex.: `4,2 MB`). Sem build/tag na lista.
  Exceções: baixando (`64% · 2,7 de 4,2 MB` + barra). No erro a linha continua `4,2 MB`, com um ⚠ vermelho no lugar da seta.
- **Detalhes de dev expandem no lugar**: tocar no cartão abre os detalhes; um aberto por vez; seta ⌄/⌃ ao lado do tamanho.
- **Navegação pelo menu ⋮** (Buscar novidades, Escolher apps, Ajustes), abrindo telas próprias em vez de diálogos.

## Cores
Valores para `res/values/colors.xml` (Claro) e `res/values-night/colors.xml` (Escuro).

| Token                  | Claro     | Escuro    | Uso |
|------------------------|-----------|-----------|-----|
| `fundo`                | `#F2F6EF` | `#0B110D` | fundo da janela |
| `superficie`           | `#FFFFFF` | `#151E18` | cartões, grupos, menu |
| `superficie-2`         | `#F4F7F2` | `#1B251E` | caixa de notas da release, segmentado |
| `texto`                | `#0F1A12` | `#E7EFE8` | texto principal |
| `texto-2`              | `#5F6E63` | `#93A396` | texto secundário, rótulos |
| `primaria`             | `#168A14` | `#5BCB2E` | botões Baixar/Atualizar, progresso, interruptor ligado |
| `sobre-primaria`       | `#FFFFFF` | `#06210A` | texto/ícone sobre `primaria` |
| `primaria-suave`       | `#E3F3DC` | `#1C3A1D` | botão "Atualizado", chips selecionados, "Alterar/Limpar" |
| `sobre-primaria-suave` | `#146C12` | `#8EE06A` | texto sobre `primaria-suave`, texto de progresso |
| `erro`                 | `#C62A1E` | `#FF7A6E` | ícone ⚠, texto do Repetir, título "Último erro", Desinstalar |
| `erro-suave`           | `#FDECEA` | `#3A1C1A` | fundo do Repetir, do chip Desinstalar e do bloco "Último erro" |
| `esqueleto`            | `#E4EBE1` | `#212B24` | estado carregando |
| `trilho`               | `#E2E9DF` | `#26332A` | fundo de barras de progresso |
| `contorno`             | `#E1E7DE` | `#26302A` | divisores (nos detalhes a 70%) |
| `neutro-tonal`         | `#EBF0E8` | `#243028` | fundo do botão Cancelar e dos chips dos detalhes |
| `cabecalho-inicio`     | `#7CC51E` | `#3F7F12` | gradiente do cabeçalho (topo/esquerda) |
| `cabecalho-fim`        | `#00930F` | `#05570E` | gradiente do cabeçalho (baixo/direita) |

O verde da marca vem do logo: `#74C01C` → `#00940F`. No escuro, o cartão não tem sombra, só uma borda branca a 6%.
No Figma as cores estão aplicadas como variantes `Tema=Claro/Escuro`: o plano Starter só permite 1 modo por coleção de variáveis.

## Tipografia
Fonte principal: **Plus Jakarta Sans** (Google Fonts, OFL). Detalhes técnicos: **JetBrains Mono**.
No Android: colocar os `.ttf` em `res/font/` ou `assets/` e carregar com `Typeface.createFromAsset` (funciona no minSdk 24, sem biblioteca).
Alternativa sem arquivos extras: Roboto do sistema com os mesmos tamanhos e pesos.

| Estilo          | Fonte / peso              | Tamanho / altura da linha |
|-----------------|---------------------------|---------------------------|
| Título/App bar  | Plus Jakarta Sans ExtraBold | 24 / 30 |
| Título/Seção    | Plus Jakarta Sans Bold    | 18 / 24 |
| Cartão/Nome     | Plus Jakarta Sans Bold    | 16 / 22 |
| Cartão/Meta     | Plus Jakarta Sans Medium  | 13 / 18 |
| Botão           | Plus Jakarta Sans Bold    | 14 / 18 |
| Corpo           | Plus Jakarta Sans Medium  | 14 / 20 |
| Rótulo          | Plus Jakarta Sans SemiBold | 12 / 16 (seções em maiúsculas, +8% de espaçamento) |
| Dev/Valor       | JetBrains Mono Medium     | 12 / 18 |

## Medidas
- Tela de referência: 412 × 915 dp.
- Margem lateral: 16 dp. Espaço entre cartões: 10 dp.
- Cartão: padding 14, raio 20, ícone 52 com raio 14, 14 entre ícone e texto.
- Botão de ação: **largura fixa de 132 dp** (todos iguais, conteúdo centralizado), padding vertical 9, raio 999, ícone 16 + 6 de espaço.
- Cabeçalho: 212 dp de altura; barra do app em y = 48 (44 dp), chips em y = 112 (20 dp abaixo da barra), lista em y = 172 (sobrepõe 40 dp).
- Rolando: o cabeçalho encolhe até 166 dp (barra + chips fixos); os cartões passam por baixo e somem numa faixa de 32 dp.
- Grupos (Ajustes / Escolher apps): raio 20; itens com padding 16 × 12; divisores de 1 dp com recuo.
- Ícones de interface: traço 2 px, pontas arredondadas (estilo Lucide), 16/20/22 dp.

## Componentes (página Final → seção "Componentes")
- **Cartão de app**: `Estado` × `Tema`. Estados:
  - **Não instalado**: tamanho + botão **Baixar** (preenchido).
  - **Atualização**: tamanho + botão **Atualizar** (preenchido).
  - **Atualizado**: tamanho + **Atualizado** (tonal, com ✓, desabilitado).
  - **Baixando**: `64% · 2,7 de 4,2 MB`, barra de progresso e botão **✕ Cancelar** (tonal: fundo `neutro-tonal`, sem borda, mesma largura).
  - **Erro**: `4,2 MB` + ⚠ vermelho (triângulo preenchido, 15 dp) no lugar da seta + botão **Repetir** (tonal: fundo `erro-suave`, texto e ícone `erro`).
    Um único estado para qualquer falha (download, API, APK inválido, instalação). O motivo fica no expandido.
  - **Carregando**: esqueleto no ícone, na 2ª linha e no botão (o nome já vem do `apps.json`).
  - **Expandido**: detalhes de dev (ver abaixo).
  - **Erro expandido**: igual ao Expandido, com ⚠ + ⌃ na 2ª linha, botão Repetir e o bloco **Último erro** logo abaixo do divisor.
- **Botão de ação**: `Ação` (Baixar / Atualizar / Atualizado / Repetir) × `Tema`, todos com 132 dp de largura.
  O esqueleto do botão (carregando) também tem 132 dp, então a coluna da direita fica sempre alinhada.
- **Interruptor**: `Ligado` × `Tema`, 48 × 28.
- **Ícone de app** (página Direções): estilo do logo (gradiente diagonal, ondas brancas a ~8–10%, sombra longa a 10%,
  glifo branco). Cada app tem a sua cor; o GEG Store é o carrinho verde. O arredondamento é definido onde o ícone é usado.

### Cartão expandido (detalhes de dev)
Abaixo de um divisor:
- **Repositório**: `geg-labs/financas`
- **Pacote**: `com.geg.financas`
- **Instalada**: tag instalada + há quanto tempo
- **Release**: tag + data/hora de publicação
- **Arquivo**: nome do `.apk` + tamanho

Cada linha tem um divisor de 1 dp em `contorno` a 70% entre ela e a próxima, para guiar o olho do rótulo ao valor.
Valores em JetBrains Mono. Depois vem a caixa **Notas da release** (corpo da release, até 3 linhas) e os chips de ação:
**GitHub** (abre a release), **Versões anteriores**, **Copiar link**, **Desinstalar** (em vermelho).
Os chips seguem o padrão tonal dos botões, sem borda: neutros com fundo `neutro-tonal`; **Desinstalar** com fundo
`erro-suave` e texto `erro`; **Copiar erro** (dentro do bloco vermelho) com fundo `superficie` e texto `erro`.

### Bloco "Último erro" (estado Erro expandido)
Caixa com fundo `erro-suave`, raio 14, padding 12:
- ⚠ + **Último erro** (Rótulo, `erro`)
- mensagem curta do catálogo (Corpo, `texto`), ex.: `Download parou em 26% · tempo esgotado`
- URL que falhou (Dev/Valor, `texto-2`, quebra em várias linhas)
- `Hoje, 14:40 · 2 tentativas` (Rótulo, `texto-2`)
- chip **Copiar erro** (fundo `superficie`, texto `erro`): copia mensagem técnica, URL, código HTTP e hora

Catálogo de mensagens curtas:
| Situação | Mensagem |
|---|---|
| Timeout no download | `Download parou em N% · tempo esgotado` |
| Sem rede | `Sem internet` |
| HTTP 403/429 com `X-RateLimit-Remaining: 0` | `Limite do GitHub atingido · libera às HH:MM` (+ dica: adicionar token em Ajustes) |
| Repo/release não encontrado (404) | `Release não encontrada` |
| Release sem `.apk` | `Release sem APK` |
| APK corrompido / não abre | `APK inválido` |
| Assinatura diferente da instalada | `Assinatura diferente · desinstale antes` |
| Usuário recusou a instalação | `Instalação cancelada` |
| Outro | `Erro HTTP 500` (ou a classe da exceção) |

## Animações
Definidas aqui; a sensação final é ajustada no aparelho depois de implementar (`ValueAnimator` / `View.animate()`, sem biblioteca).

| Momento | O que anima | Duração / curva |
|---|---|---|
| Download falha | onda da barra achata e muda de verde para `erro`; Cancelar desbota para 40% | 200 ms, ease-out |
| Pausa | barra vermelha parada visível | ~1 s |
| Vira estado Erro | barra e texto de progresso somem, `4,2 MB ⚠` entra; botão troca para Repetir | 150 ms, fade |
| Expandir/recolher cartão | altura + seta gira 180° | 250 ms, ease-in-out |

Na página Final há a seção **Transição · download → erro** com os três passos.

### Ondas do logo (identidade em movimento)
Bem sutis. Seção **Ondas · movimento** na página Final.
1. **Cabeçalho em repouso**: cada linha do padrão orgânico vai e volta na horizontal (±16 dp, ciclo de 20 s, ease-in-out),
   com velocidades diferentes por camada (1×, 0,7×, 1,3×). Pausa quando a Activity não está visível e quando o sistema
   está com animações desligadas (`Settings.Global.ANIMATOR_DURATION_SCALE == 0`).
2. **Puxar para atualizar** (substitui o círculo padrão): o cabeçalho estica com o dedo e as ondas sobem e ficam mais
   altas (até 1,7×). No lugar dos chips aparece `Solte para buscar` e depois `Buscando… 3 de 6`; ondas balançam (1,2 s)
   até terminar e voltam ao repouso em 400 ms.
3. **Barra de download em onda**: a parte baixada é uma linha senoidal (amplitude 2 dp, comprimento 12 dp, traço 3 dp)
   que corre para a direita (1 comprimento a cada 1,5 s); o restante é trilho reto. Ao completar, achata em 200 ms;
   ao falhar, achata e fica vermelha. Desenho com `Path` num `View` próprio, sem biblioteca.

### Interruptor (on/off): ondulação do toque
Seção **Interruptor · ondulação do toque** (Escolher apps e Ajustes). Ao ligar, a bolinha desliza (200 ms, ease-in-out)
e solta uma onda verde que nasce do centro dela e se espalha pelo trilho com a borda ondulada (6 ondas, amplitude
1 dp → 0), como uma gota caindo na água; em 300 ms (ease-out) o trilho fica verde liso. Ao desligar, o verde encolhe de
volta para dentro da bolinha. No Android: `View` própria que desenha o trilho e o `Path` ondulado com `clipPath`,
animada por `ValueAnimator`, sem biblioteca. Os chips de filtro ficam com a troca simples (sem onda).
Valores medidos nos quadros do Figma (em dp, tamanho real): raio da onda 11 → 14,5 → 25 → 30 → cobre o trilho e
amplitude da borda 1,5 → 1,5 → 1,75 → 0,75 → 0, em 0 / 80 / 160 / 240 / 300 ms. Bolinha de 22 dp (3 dp de folga);
no toque, halo `primaria` a 18% (14 dp) dentro dela. Trilho desligado `#C9D2C6` / `#3A463D` (`interruptor_off`);
bolinha branca, e no escuro ligada fica `#06210A` (`sobre-primaria`).

### Rolagem
Seção **Rolagem · cartões somem suave**. Os cartões passam por baixo do cabeçalho fixo e somem numa faixa de 32 dp
(opacidade 100% → 0%, escala 1 → 0,97), sem corte seco. No Android: `listView.isVerticalFadingEdgeEnabled = true` +
`setFadingEdgeLength(32 dp)`, e um `OnScrollListener` ajusta alpha/escala do primeiro item visível.

## Telas
1. **Lista** (Claro/Escuro). Cabeçalho em gradiente com: logo, "GEG Store", busca, menu ⋮ e a linha de **chips de filtro**
   (Todos 6 · Atualizações 1 · Em dia 1 · Não instalados 1 · Com erro 1), que rola para o lado. Sem texto de resumo:
   as contagens já estão nos chips. **Atualizar tudo** aparece como faixa no topo da lista quando o chip Atualizações está ativo.
   A lista mostra todos os estados.
2. **Lista · detalhes abertos**: o cartão de Finanças expandido no lugar.
3. **Lista · menu ⋮**: popup com Buscar novidades, Escolher apps, Ajustes.
4. **Escolher apps**: barra com voltar e recarregar; busca; filtros por dono (Todos / geg-labs / gabrielescorelguerra);
   grupos **Na loja** e **Outros repositórios**. Cada linha tem ícone, nome do repo, dono + "APK em build-N" ou
   "sem release com APK" e um interruptor. Repos do `apps.json` aparecem com cadeado (fixos). No fim,
   **Adicionar repositório por endereço**.
5. **Ajustes**:
   - **GitHub**: token (status e final do token, botão Alterar) e limite da API com barra de uso.
   - **Aparência**: tema Sistema / Claro / Escuro.
   - **Atualizações**: verificar em segundo plano a cada 6 h, notificar, baixar só no Wi-Fi.
   - **Armazenamento**: APKs baixados (quantidade e tamanho, botão Limpar) e apagar o APK depois de instalar.
   - **Sobre**: versão da loja (abre o repo) e origem da lista de apps.

## Fluxos (página "Fluxos (claro)", clicável em Apresentar)
1. **Expandir cartão**: tocar no cartão abre os detalhes no lugar; tocar de novo fecha; abrir outro fecha o anterior.
2. **Menu ⋮**: abre o popup (Buscar novidades, Escolher apps, Ajustes). Tocar fora fecha. As telas abertas pelo menu têm botão voltar.
3. **Busca**: a lupa transforma o cabeçalho num campo branco, abre o teclado e filtra a cada letra por nome do app
   e nome do repo (sem diferenciar maiúsculas e acentos). O ✕ limpa o texto. Sem resultado, aparece um atalho para "Escolher apps".
4. **Muitos apps**: filtro com chips (decidido).
   - **4A · Chips** (escolhido): filtros em pílula no cabeçalho (Todos · Atualizações · Em dia · Não instalados · Com erro, com contagem).
     Em "Atualizações" aparece a faixa "Atualizar tudo". Chips com contagem 0 somem.
   - **4B · Seções** (descartado): lista em blocos (Precisa de atenção · Em dia · Não instalados) que recolhem ao tocar no título.

## Funcionalidades sugeridas pelo design
### Lista
- Chips de filtro com contagem no cabeçalho (substituem o resumo em texto).
- **Atualizar tudo**: baixa e instala em fila os apps com atualização.
- **Busca/filtro** por nome.
- Tamanho do APK na 2ª linha (`asset.size` da API de releases, já disponível na mesma chamada).
- Progresso com MB baixados e **cancelar download**.
- Erro sinalizado com ⚠ no cartão, motivo legível no expandido (catálogo acima) e botão **Repetir** no próprio cartão.
- Esqueleto de carregamento em vez do texto "Carregando…".

### Cartão expandido
- Mostrar repo, pacote, tag instalada × tag da release, data da release, nome do arquivo e **notas da release** (`body`).
- **Abrir no GitHub** (URL da release).
- **Versões anteriores**: lista as releases com APK para instalar uma mais antiga (só funciona se o `versionCode` for
  menor e o usuário desinstalar antes; avisar).
- **Copiar link** do APK.
- **Desinstalar** (`ACTION_DELETE` com `package:`).

### Escolher apps
- Busca e filtro por dono.
- Indicar se o repo tem release com APK (e qual tag) antes de marcar.
- Repos do `apps.json` como fixos (cadeado, não dá para desmarcar).
- **Adicionar repositório por endereço** (`dono/repo` ou URL), inclusive de donos fora de `OWNERS`.

### Ajustes (substitui o diálogo de token do menu)
- Token: status ("configurado · termina em …XXXX"), trocar ou remover.
- **Limite da API** (`/rate_limit`) com barra de uso e horário de renovação.
- Tema: Sistema / Claro / Escuro.
- **Verificação em segundo plano** e **notificação** de atualização (exige `JobScheduler`/`WorkManager`; sem biblioteca: `JobScheduler`).
- Baixar só no Wi-Fi.
- Ver e limpar os APKs baixados; apagar o APK depois de instalar.
- Sobre: versão da loja e link do repo.

## Implementação (para uma sessão futura)
- Tudo continua em views programáticas: cartões com `GradientDrawable`, cabeçalho com `GradientDrawable` (orientação TL_BR)
  e o padrão orgânico como `VectorDrawable` por cima. A expansão é um `Set<String>` de repos abertos + `notifyDataSetChanged()`.
- Começar por: cores novas, cabeçalho, cartão com tamanho + expansão e tela de Ajustes (movendo o token para lá).
  Segundo plano, notificações e versões anteriores ficam depois.
- Validar sempre pelo build do GitHub Actions (não há SDK no ambiente do Claude).
