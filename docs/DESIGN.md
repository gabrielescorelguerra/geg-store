# Design da GEG Store

**Guia comum geg-labs** (tokens, componentes, movimento, ícones): https://github.com/geg-labs/.github/tree/main/design
— a loja segue o nível **Estrito** e é a implementação de referência. Biblioteca no Figma:
https://www.figma.com/design/ZVnuHxZBYCavzsDaWTqVX5

Arquivo Figma da loja (telas e propostas): https://www.figma.com/design/NhnU3tu6YZyTlazm0kmcAF
- Página **GEG Store · Final (A)**: componentes e telas da direção escolhida.
- Página **Direções**: as 3 propostas iniciais (A · Laboratório, B · Terminal, C · Bento) e os ícones de app.

Este documento guarda só o que é específico da loja. Cores, tipografia, medidas, sombras, animações (ondas,
interruptor, cascata, rolagem) e a anatomia dos componentes estão no guia comum; mude lá primeiro.

## Direção escolhida: A · Laboratório
Puxa direto do logo da geg-labs: cabeçalho com gradiente verde e padrão orgânico, cartões brancos (ou escuros)
flutuando por cima do cabeçalho, botões em pílula. Lista de apps (não grade), menu ⋮ no topo.

Decisões tomadas com o dono:
- **Lista**, um cartão por app.
- **2ª linha do cartão = só o tamanho do APK** (ex.: `4,2 MB`). Sem build/tag na lista.
  Exceções: baixando (`64% · 2,7 de 4,2 MB` + barra). No erro a linha continua `4,2 MB`, com ⚠ vermelho antes e a seta ⌄ depois.
- **Detalhes de dev expandem no lugar**: tocar no cartão abre os detalhes; um aberto por vez; seta ⌄/⌃ ao lado do tamanho.
- **Navegação pelo menu ⋮** (Buscar novidades, Escolher apps, Ajustes), abrindo telas próprias em vez de diálogos.

## Uso dos componentes na loja
Anatomia e medidas em `componentes.md` do guia (Cartão de app, Botão de ação, Chips, Interruptor, Menu, Diálogo, Cabeçalho).
- **Cartão de app**: um único estado **Erro** para qualquer falha (download, API, APK inválido, instalação); o motivo
  fica no expandido. **Carregando** já mostra o nome (vem do `apps.json`). **Erro expandido**: ⚠ + ⌃ na 2ª linha,
  botão Repetir e o bloco **Último erro** logo abaixo do divisor.
- **Ícone de app**: a loja é o carrinho verde; os ícones dos outros apps estão na página Direções.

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

## Animações específicas da loja
Valores gerais em `movimento.md` do guia. Aqui só a sequência do download:

| Momento | O que anima | Duração / curva |
|---|---|---|
| Download falha | onda da barra achata e muda de verde para `erro`; Cancelar desbota para 40% | 200 ms, ease-out |
| Pausa | barra vermelha parada visível | ~1 s |
| Vira estado Erro | barra e texto de progresso somem, `⚠ 4,2 MB ⌄` entra; botão troca para Repetir | 150 ms, fade |

Na página Final há a seção **Transição · download → erro** com os três passos.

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
