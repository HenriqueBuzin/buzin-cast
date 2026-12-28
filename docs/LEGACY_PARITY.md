# Paridade dos aplicativos Fire OS legados

**Regra de lançamento:** não atualizar nenhuma ficha de loja nem substituir os
APKs oficiais até demonstrar paridade integral com as versões atuais
correspondentes (geral e DE/AT). Build de desenvolvimento, teste aprovado ou
compatibilidade de assinatura isoladamente não satisfazem essa regra.
A paridade inclui as funções, interface/navegação, configuração, comportamento
dos protocolos, segurança e preservação de dados; diferenças de hardware ou de
SO não devem ser ocultadas. Uma limitação que impeça equivalência continua
pendente, não vira automaticamente item aprovado.

## Inventário e evidências

A referência de desenvolvimento é o frontend atual na main
(`app/src/main`) e seu motor compartilhado, confrontados com o frontend
`fireos-legacy` e o motor `fireos3-runtime`. As versões oficiais publicadas,
quando disponíveis, também devem ser comparadas por execução, não apenas fonte.

| Área | Ponto de comparação/critério | Estado |
| --- | --- | --- |
| Configurações e migração | Mesmas chaves, defaults, controles, comportamento, reinício e persistência; preservar valores de versões anteriores | Em andamento |
| AirPlay | Espelhamento, ALAC/AAC, fotos, URL/FCUP, metadados, controle, PIN/consentimento, troca de remetente | Implementação parcial com testes; equivalência ponta a ponta pendente |
| Descoberta e rede | Modos de descoberta, USB exclusivo, seleção de interfaces, recuperação, protocolos adicionais | Seleção USB sem fallback implementada; isolamento real e equivalência de todas as interfaces pendentes |
| Vídeo e áudio | Resolução explícita/automática/orientação, FPS, codecs anunciados, latência, SDR, volume, buffering, atraso, opções avançadas | Resolução/FPS explícitos, buffering configurável e tela cheia manual/automática implementados; orientação automática/forçada e anúncios implementados; validação física, demais opções e capacidade real pendentes |
| Interface | Navegação TV, foco e controle remoto, layout, abas, estados, configurações, idiomas e recursos acessíveis | Comparação visual e funcional por tela pendente |
| FCast, DLNA, Cast V2 e Miracast | Comportamentos, controles e limites iguais aos da versão correspondente | Comparação de cenários e emissores físicos pendente |
| Relay, download e gravação | Mesmas funções na edição geral; mesmas restrições DE/AT, inclusive por acesso direto | Testes parciais; equivalência integral pendente |
| Instalação e segurança | Identidade, assinatura, upgrade preservando dados, TLS, licença, Amazon Live App Testing | APKs publicados/assinados e AFTM físico necessários |
| Testes e regressão | API17/API22, duas edições, cenários da versão atual, testes unitários/CI e validação física | Não concluído |

O inventário automatizado de rótulos de configurações é executável:

```bash
python3 tools/check_legacy_parity.py
```

Rótulos diferentes podem representar uma função equivalente (por exemplo,
calibração em Ferramentas); rótulos iguais não comprovam implementação. Por isso,
o inventário não calcula porcentagem de paridade e sempre declara
`parity_verified: false`. A validação de cada função deve comparar os resultados
reais nas duas versões e nos dispositivos-alvo.

### Primeiro conjunto de diferenças corrigidas no código

- A opção "Permitir nova conexão" usa o mesmo valor de preferência
  `allow_new_conn` que o app atual, e chega ao `nohold` do RAOP; a troca da opção
  reinicia o receptor. Falta confirmar o comportamento com dois emissores ativos.
- A leitura da resolução e áudio não redefine as preferências do usuário.
  Resoluções não confirmadas pelo dispositivo usam um modo efetivo conservador,
  sem alterar o valor armazenado. A leitura de `auto`, `portrait` e `landscape` agora segue a política descrita abaixo.

### Identidade e configurações em uma atualização

- O receptor usa `airplay.pem` no diretório privado do app, como o
  frontend publicado, e entrega o caminho à mesma função nativa. O primeiro
  endereço utilizável de uma interface `wlan*` ou `eth*` identifica o
  aparelho. Sem acesso a ele, o app reutiliza `fallback_mac_address` ou
  cria um endereço local persistente. Uma instalação antiga da prévia com
  apenas `receiver.key` conserva esse arquivo e o endereço da prévia.
  O probe isolado continua usando sua identidade explícita.
- As duas edições usam o componente `io.github.jqssun.airplay.SettingsReceiver`
  e as ações `LIST_SETTINGS` e `SET_SETTING` protegidas por
  `android.permission.DUMP`. A geração copia a definição das preferências
  do app atual. Alterações externas notificam a tela e o serviço já ativos,
  sem abrir o app ou criar outro serviço quando estão parados.
- O novo cenário de prévia compara as 45 preferências públicas com os
  padrões, rejeita chaves privadas e entradas inválidas, observa nome e
  limite de FPS por RTSP e mantém a conexão durante ajustes de margem,
  sincronização de volume e repetição do mesmo limite. Após encerrar e abrir
  o processo, confere os valores e a identidade AirPlay. O teste de
  substituição com os APKs assinados permanece separado e necessário.

### Busca de áudio pelo controle remoto

- No painel do emissor, manter pressionado o botão de avanço ou retrocesso
  inicia a busca por DACP. Soltar, cancelar o toque ou perder o foco encerra
  a busca. O botão OK funciona sem teclas físicas de mídia. A fila só
  envia `playresume` após o início reconhecido pelo mesmo emissor ativo.
  Os comandos de busca discreta da mídia por URL continuam separados.
- A instrumentação em `controls` verifica os pedidos HTTP com dois emissores
  simulados, incluindo repetição da tecla, cancelamento e troca do emissor.

### Descoberta e abertura automática

- O manifesto legado declara os mesmos recursos opcionais de hardware
  da versão atual, inclusive Wi-Fi e toque. Em aparelhos sem serviço de
  Wi-Fi, AirPlay, FCast, Cast V2 e DLNA dispensam o lock de multicast
  Wi-Fi. A interface ainda deve suportar multicast. A instrumentação
  `discovery` confere a declaração no pacote instalado e simula a ausência
  do serviço no contexto Android. O teste de seleção exige que Ethernet
  fique disponível em LAN e nunca substitua uma conexão USB exclusiva.
  A operação sem rádio Wi-Fi ainda exige teste em TV física com Ethernet.

- A opção de descoberta usa `usb_only`, os nomes de interface USB/RNDIS/NCM
  da versão atual e desativa FCast, DLNA e Cast V2 sem apagar seus valores.
  Sem interface USB, o modo aguarda em vez de voltar ao Wi-Fi. A mudança
  encerra o receptor anterior, inclusive quando a recuperação de rede está
  desligada. O JmDNS usa a interface selecionada; isolamento de anúncios em
  redes simultâneas e interoperabilidade em um cabo USB real estão pendentes.
  A opção é de descoberta, não um firewall para conexões diretas.
- `launch_on_connect` controla a abertura automática em conexões AirPlay
  iniciais, novos pedidos de URL remota e recepção relay. As janelas de PIN e
  aprovação e o visualizador de fotos mantêm seu comportamento independente.
- O novo cenário `discovery` exige API17 e API22 nas duas edições: abrir ou
  manter o app em segundo plano por conexão real RTSP conforme preferência,
  desativar os quatro ouvintes na ausência de USB e restaurar a rede normal
  com as preferências preservadas. Não substitui teste de USB físico.

### Configurações de mídia e apresentação

- A margem da TV e o limite de FPS usam os padrões da versão atual
  quando a preferência está ausente, tem tipo incorreto ou está fora do
  intervalo. A margem padrão é de 2% e o limite padrão é de 30 FPS.
  Selecionar um perfil grava explicitamente a taxa escolhida. A leitura
  não regrava os valores e o limite do aparelho afeta apenas a taxa efetiva.
- Resolução explícita e FPS persistem e chegam à configuração nativa após
  reiniciar o receptor. A tela distingue o valor solicitado do modo efetivo
  quando a capacidade detectada do dispositivo limita a escolha. Os valores
  simbólicos migrados permanecem intactos e podem ser selecionados na interface.
  As dimensões seguem o painel e a orientação solicitada sem ultrapassar
  os limites legados. API21+ consulta o decodificador AVC; API17 usa um
  ajuste conservador dentro dos limites já conhecidos (não presume que
  os limites máximos possam ser transpostos).
- O buffer ALAC/AAC manual e o percentil adaptativo usam as mesmas chaves de
  preferências; uma alteração reconfigura o decodificador de áudio no próximo
  pacote, reintroduzindo a latência inicial sem reiniciar a sessão RTSP.
- O espelhamento respeita a opção de abertura em tela cheia. A prévia e a tela
  cheia mantêm a mesma TextureView/Surface; Voltar retorna à prévia do fluxo.
  Caso a área da prévia esteja parcialmente fora da tela, o vídeo fica coberto
  para não sobrepor outras linhas da interface.
- As preferências de decodificador `force_sw_alac` (ligada por padrão) e
  `force_sw_aac` (desligada) são armazenadas independentemente do anúncio
  de codecs. O modo efetivo na API17/API22 é sempre o FFmpeg embarcado,
  assim como na versão atual abaixo da API23 (o factory NDK pode falhar).
  O frontend distingue valor solicitado e efetivo, e a alteração não
  reinicia a sessão, decodificador ou AudioTrack. O runtime rejeita uma
  solicitação nativa inconsistente que tente desativar o software, e
  informa o backend realmente criado nas estatísticas. PCM cru continua
  usando o decoder PCM, não FFmpeg. `media_settings` exige reprodução real
  de ALAC, AAC-LC e AAC-ELD (480/512 amostras), mudança independente de
  preferências, áudio contínuo e a mesma sessão/saída. Não promete
  decodificação por hardware nos aparelhos antigos nem mede latência física.
- Quatro opções avançadas preservam as chaves/defaults atuais, inclusive
  a prioridade do decoder de áudio (`priority=true`), marcação SDR
  (`enforce_sdr=true`), descarte interno (`allow-frame-drop=true`) e
  taxa de operação (`operating_rate=auto`). As chaves MediaFormat são
  aplicadas somente nas APIs compatíveis: respectivamente, tags SDR
  BT.709/faixa limitada/transferência a partir de API24, controle de
  descarte API29 e taxa máxima 32767 explicitamente ligada a partir de
  API23. O modo Auto mantém o padrão seguro do sistema no legado, sem
  reproduzir a heurística GPU/codec da versão atual. SDR é marcação de
  formato, não conversão HDR; o descarte interno não substitui os limites
  defensivos da fila/sincronização. A prioridade do codec de áudio não
  se aplica ao FFmpeg; a prioridade da thread de áudio permanece separada.
  Nas API17/API22 a interface sinaliza a indisponibilidade e preserva
  a preferência; nenhum desses parâmetros é enviado ao codec. Uma
  configuração opcional rejeitada em API posterior libera o codec e testa
  uma única vez a configuração AVC sem hints. O cenário de mídia exige
  controles, reinício, valores aplicados e frames AVC reais sem hints
  indisponíveis; não comprova que um decoder físico moderno honra esses
  parâmetros.
- HEVC em progresso: o runtime agora possui parser Annex-B limitado a
  Main 8-bit 4:2:0, VPS/SPS/PPS separados, dimensões e janela de conformidade
  validadas, recuperação por quadro de acesso aleatório e configuração do
  `MediaCodec` `video/hevc` a partir de API21. Uma fila de validação local
  explícita permite alimentar o decodificador com vídeo sintético 322×242
  (codificado 336×256); o cenário registra se houve saída real, ausência de
  decoder ou API incompatível. O CI 51984531588 (geral e DE/AT) registrou
  `unsupported_api` em API17 e `decoded_cropped_main` em API22; a
  coleta de evidência rejeitou as linhas CRLF do ADB, agora tratadas
  com validação estrita de unicidade e estado por SDK.
  O callback de captura carrega o codec real e os três parameter sets
  dentro do limite de 4 MiB, preservando a marca HEVC para o muxer MKV
  e o relay de saída. O diagnóstico usa o codec de entrada, não H.264
  fixo. A prévia local exige callback com configuração e dimensões
  válidas, além da saída real. O CI 52014565274 passou nas duas edições.
  A recepção relay aceita HEVC Main em API21+ com decoder anunciado pelo
  sistema, sem modificar o protocolo BZCAST02. A fila de 16 pacotes/4 MiB
  mantém a configuração limitada mesmo durante overflow/stall e aguarda
  um quadro de acesso aleatório; troca de codec invalida configurações
  antigas. Antes da primeira Surface, a mesma fila fica retida sem bloquear
  o worker de saída. A instrumentação exige decodificação real via
  LegacyRelayPlayback após overflow pré-Surface, ou rejeição explícita em
  API/decoder incompatível, separada da evidência de prévia local.
  Uma etapa independente `hevc_transport` foi acrescentada às duas
  matrizes de CI: canal BZCAST02 autenticado pelo serviço real, HEVC→AVC→HEVC
  quando disponível, rejeição explícita em API/decoder incompatível e nova
  sessão AVC sem substituir o receptor nativo. Na edição geral capaz,
  o tap sintético usa o mesmo packet builder do runtime, grava 60 quadros
  HEVC 322×242 e 60 blocos PCM estéreo 44,1 kHz, exige playback local,
  acesso via URI, exclusão, ffprobe e decodificação FFmpeg independentes,
  com SHA-256 vinculado ao relatório. A edição DE/AT deve impedir a
  gravação. O gate compara a capacidade com a prévia local e não aceita
  a ausência de evidências ou gravação em SDK/edição incompatível.
  Esses novos cenários ainda exigem CI verde; não são captura AirPlay
  nativa nem interoperabilidade física.
  A prévia de depuração das duas edições usa a preferência moderna
  `h265` com `auto`, `on` e `off`. O padrão é desligado. A leitura preserva
  o valor salvo mesmo em aparelho incompatível. O controle exibe a escolha
  e o estado efetivo do receptor. A configuração de loja mantém AVC.
  Apenas API21+, espelhamento anunciado e decoder Main que
  divulgue suporte às dimensões alinhadas e FPS do modo, com limite
  conservador de 1080p/60, podem autorizar o bit 42 e o callback H.265.
  O mesmo componente de decoder é selecionado por nome no player; se uma
  mudança de modo não for suportada, preserva-se o último modo válido.
  A prova isolada no cenário media_settings usa o receptor nativo, o
  callback de seleção e a thread JNI com fixture sintética. Verifica a
  rejeição de HEVC com a opção desligada, espelhamento oculto e plataforma
  incompatível, e confirma AVC nesses casos. Quando elegível, exige
  saída real e o callback de captura HEVC. O gate independente verifica
  os bits 7/42 no TXT gerado e no plist RTSP /info, modo 336×256/30 e
  hashes dos artefatos. Esses testes não estabelecem negociação criptográfica
  com remetente Apple real, não substituem testes físicos e ainda exigem
  CI verde. Inventário de decoder não certifica desempenho.
  Automático usa uma lista conservadora de decoders conhecidos no legado.
  Ligado admite outros fornecedores dentro dos mesmos limites de segurança.
  A identificação de GPU e a comparação de desempenho AVC/HEVC da versão
  atual ainda precisam ser validadas no legado. O player verifica o tamanho
  codificado do SPS antes da captura e da reprodução. Erros de parâmetros
  ou do decoder nativo invalidam o fluxo HEVC e permitem retomar em AVC.
  O cenário `advertisement` altera a preferência na interface, espera a
  substituição do receptor e verifica TXT AirPlay por DNS-SD, /server-info e
  /info em automático, ligado, espelhamento oculto, restaurado e desligado.
  Quando elegível, exige recuperação AVC na mesma sessão após SPS truncado.
  A gravação na edição geral exige a passagem dos 60 quadros sintéticos
  por JNI, player e callback de captura quando o modo padrão permite HEVC.
  Caso o decoder local exista sem suporte ao modo anunciado, o relatório
  distingue a entrada direta no gravador (`synthetic_sink`). O gate compara
  a rota com a oferta medida no cenário de anúncio e impede classificá-la
  como gravação da sessão nativa. Os novos testes aguardam validação Android.
- Calibração: o controle remoto é interceptado pela Activity enquanto a
  prévia está aberta, inclusive sem foco no botão e em touch mode. A
  margem só persiste na liberação de OK; Voltar cancela. O cenário exige
  a alteração do rascunho antes de salvar e mantém a validação de cancelamento.
  A limpeza do emulador após timeout de uninstall verifica ausência exata
  do pacote, com uma repetição limitada se necessário.
- O alinhamento de quadros usa `scheduled_output_buffer_release`, desligado
  por padrão e aplicado após reinício. Com áudio, usa o relógio PCM existente;
  sem áudio ancora timestamps de vídeo no relógio monotônico, com
  reancoragem em saltos e espera máxima de 250 ms. API21+ usa o timestamp
  de liberação do MediaCodec; API17 espera por software e usa a liberação
  compatível original (não oferece agendamento nativo de VSYNC). O cenário
  de mídia verifica a preferência, a saída real AVC, o backend selecionado,
  a espera por timestamps e a desativação. Não comprova precisão de VSYNC
  ou latência percebida no painel físico; elas continuam pendentes.
- O cenário `media_settings` exige API17/API22 nas duas edições, com fluxo
  AVC/ALAC sintético passando pelo decodificador real; verifica o tamanho/FPS
  nativo, mudança de buffer sem reinício RTSP e transições na mesma Surface.
  Comparação visual, latência percebida e hardware real continuam pendentes.

### Anúncios e parâmetros AirPlay

- Os três anúncios (vídeo URL, espelhamento, áudio) usam as mesmas chaves
  e defaults da versão atual. São aplicados antes de registrar os TXT
  nativos e do início da descoberta; desativar áudio retira o anúncio RAOP,
  desativar vídeo retira os bits URL/HLS e bloqueia o callback de URL,
  e desativar espelhamento retira seu bit de descoberta. Desativar anúncio
  de áudio/espelhamento não é uma política de firewall para conexões diretas.
- O overscan e o atraso de áudio anunciado ao emissor usam os valores de
  preferência da versão atual e as mesmas opções UxPlay (`overscanned`,
  `audio_delay_micros`). O valor -1 preserva o default nativo; zero é uma
  substituição válida. Não é uma alteração do buffer de reprodução local.
- O cenário `advertisement` consulta DNS-SD via rede, confronta os bits
  de `/server-info`, testa a remoção/restauração do RAOP, a troca de sessão
  e os valores de overscan/latência nos quatro alvos. O parser Python
  independente confere o plist binário de RTSP `GET /info` e os cabeçalhos
  `Audio-Latency` de `RECORD`: default, zero, 500 ms e restauração. São
  armazenados hashes das respostas capturadas e o gate as revalida.
  Ainda é necessário medir o comportamento percebido no emissor físico.

### Orientação e resolução automáticas

- `portrait` e `landscape` forçam a orientação anunciada, e `auto` segue
  as dimensões/orientação do painel. Uma mudança de orientação conflitante
  com o modo fixo não altera o anúncio. A versão antiga preserva o limite
  de AVC do aparelho, ainda que o painel ou a preferência peça mais.
- Uma alteração de orientação com Auto ativo usa os setters nativos UxPlay
  de largura, altura, FPS e período de atualização para as próximas
  negociações, sem recriar o receptor nem o decodificador. O carregamento
  inicial também usa os mesmos setters.
- O cenário `orientation` exige os seis plists RTSP de modos fixos e
  automáticos, preservação da Surface e sessão durante callback de orientação
  com AVC sintético ativo, e validação independente na API17/API22 de cada
  edição. A rotação do dispositivo é simulada pela chamada de configuração
  Android; decodificação de dimensões retrato reais e hardware físico seguem
  pendentes.

### Sincronização do volume AirPlay

- O controle de configurações `sync_client_volume` usa a chave, a tradução e o
  default da versão atual. A alteração é aplicada durante a mesma sessão:
  com sincronização, o volume do emissor passa ao stream de música Android
  sem aplicar atenuação duplicada; sem sincronização, o volume do Android
  permanece independente e o ganho do emissor afeta PCM e mídia URL AirPlay.
- O receptor responde a GET_PARAMETER de volume com o valor do stream de
  música (sincronizado) ou do emissor (não sincronizado). O mute de -30 dB
  equivale a -144 dB, tal como na edição moderna.
- A leitura do índice Android durante conexões AirPlay evita o eco de uma
  alteração própria. Alterações locais geram comandos DACP limitados por
  direção, 32 passos e 800 ms de espera por confirmação. O volume anterior
  é restaurado quando o último cliente sai após silenciar o stream, desde
  que ele ainda esteja silenciado. A política não modifica playback local,
  FCast/DLNA ou relé quando estes são donos da saída.
- As barras da TV e do emissor aceitam o direcional, toque, arrasto e ações
  de acessibilidade. O valor do emissor volta ao último nível confirmado ao
  soltar a barra. Quando muda o emissor, o serviço descarta o alvo anterior e
  a interface cancela o gesto. Um toque cancelado antes do arrasto não envia
  comandos. O mudo da TV só é restaurado quando a última conexão termina.
- O cenário `controls` agora exige a evidência de volume com RTSP persistente,
  índices reais de AudioManager, alteração de configuração sem reinício,
  consultas, ganho, direcional, arrasto, cancelamento, retorno DACP e
  restauração após mute, nas
  duas APIs e edições. Não mede amplitude física de HDMI, controle remoto
  real ou rotas de volume fixo; estas continuam pendentes de validação.
  A consulta usa um snapshot atualizado no thread principal; mudanças
  externas de volume são observadas a cada 200 ms durante a conexão.

### Progresso da faixa AirPlay

- A tela de áudio exibe o tempo decorrido, a barra de progresso e a duração.
  O DACP do aplicativo atual permite avançar e retroceder mantendo o botão
  pressionado. A barra é informativa porque esse player não oferece salto
  direto para uma posição.
- Quando a capa chega antes do texto, a faixa usa o título desconhecido
  traduzido, oculta artista e álbum vazios e identifica a capa para o leitor
  de tela. A duração aparece como `--:--` até o emissor informá-la. O relógio
  compartilhado com o app atual inclui horas nas faixas longas.
- O cenário `metadata` injeta pacotes sintéticos nos callbacks nativos. Ele
  confere capa e texto, a passagem do contador RTP pelo limite de 32 bits,
  o avanço na tela, a pausa, a retomada e a limpeza na troca de emissor.
  A instrumentação gera uma imagem da tela pausada. A CI verifica o PNG e
  vincula seu SHA-256 ao relatório de cada edição e API. A comparação com
  as telas dos aplicativos publicados em aparelhos físicos segue pendente.

### Título de mídia por URL

- O player usa o título recebido do Media3 na tela e nos controles do Android.
  Se a próxima mídia vier sem título, a tela oculta o campo e o Android recebe
  o nome do aplicativo. O player descarta textos longos, caminhos absolutos,
  URLs com esquema e títulos com parâmetros de consulta identificáveis.
- O cenário `fcast` alterna dois MP4 com a mesma duração, áudio e vídeo.
  O teste verifica o título incorporado e sua remoção após trocar de mídia
  na tela e em `RemoteControlClient`. A validação com emissores e aparelhos
  físicos continua pendente.

### Busca por posição em vídeo

- A barra de vídeo aceita arrasto e saltos de dez segundos com o direcional.
  O relógio alterna entre tempo decorrido e restante, com horas para vídeos
  longos. A escala vai da esquerda para a direita em todos os idiomas.
  Sem duração conhecida ou permissão de busca no Media3, a barra fica inativa.
- O player mantém o alvo durante o arrasto e, ao soltar, espera a confirmação
  por até três segundos, com tolerância de dois segundos. O serviço confere
  a tela ativa e a mídia de origem. A fila do player descarta movimentos
  substituídos e verifica novamente a duração e a disponibilidade de busca.
- Em `fcast`, o teste move um vídeo pausado para o meio e de volta ao início,
  confere a posição comunicada ao emissor e alterna o relógio. Um toque
  cancelado e outro iniciado antes da troca de vídeo não devem reposicionar
  a mídia. A troca utiliza dois arquivos de duração idêntica.

### Controles sobre o vídeo

- O vídeo pronto inicia sem a faixa. OK, Enter, cima ou baixo revelam os
  controles e levam o foco a reproduzir/pausar. Um novo OK aciona o botão.
  A faixa fica disponível durante a carga e em mídias apenas de áudio.
  Quando a faixa está oculta, esquerda e direita buscam dez segundos e
  mostram o deslocamento e o destino por um segundo.
- A faixa aberta fecha após quatro segundos de reprodução sem interação.
  Pausa, arrasto, diálogos e download suspendem a contagem. As legendas
  acompanham a borda inferior disponível e permanecem quando a faixa fecha.
- Um toque alterna a faixa. Dois toques no centro alternam a reprodução.
  Nas laterais, dois toques buscam dez segundos. Um arrasto horizontal
  altera o destino em 50 ms por pixel. A troca de mídia invalida os gestos,
  a repetição de teclas e a indicação de busca do item anterior.
- O teste `native_url` usa um vídeo de 40 segundos para conferir os gestos,
  o foco e a ocultação, além da posição de pausa em `/playback-info`.
  Os testes `url_service` e `fcast` verificam a abertura da faixa e a
  substituição da mídia. A navegação com controles físicos segue pendente.
- O botão de tamanho do vídeo alterna entre ajuste proporcional, esticar,
  preencher com corte e 100% em pixels de exibição. Cada toque reinicia a
  indicação central por um segundo e restaura o zoom. A pinça permite de
  25% a 400% quando a duração já está disponível. Cada mídia nova volta ao
  ajuste proporcional. A margem configurada da TV continua no espelhamento.
- Em `native_url`, o vídeo quadrado de 64 × 64 pixels permite conferir a
  matriz da textura nos quatro modos, o aumento por pinça simulada e a
  posição de pausa pela interface AirPlay. A renderização em aparelhos
  Fire OS e a interação em uma tela multitoque física continuam pendentes.

### Velocidade de reprodução e silêncio

- O seletor local usa a faixa de 0,2× a 4×, passos de 0,1×, barra por toque
  e direcional, retorno a 1× e a opção de pular silêncios. Os dez atalhos
  da versão atual convivem com 0,25× e 1,25× do legado. A seleção mantém o
  painel aberto. Voltar e Fechar devolvem o foco ao controle de velocidade.
- O player lê a velocidade e a opção de silêncio do Media3. O serviço e a
  fila de reprodução conferem a mídia de origem antes de aplicar alterações.
  A troca de vídeo fecha o painel e inicia outro player com o salto de
  silêncio desativado. Comandos externos mantêm seus limites de velocidade.
- O cenário `fcast` exige a evidência `url_options`. Com o vídeo pausado,
  testa atalhos, botões, toque, direcional e retorno a 1×, confere a taxa e
  a posição no TCP e verifica a opção de silêncio no player e no serviço.
  Um novo Play substitui o vídeo com o painel ainda aberto. A validação
  acústica com trechos de áudio silenciosos em Fire TV continua pendente.

### Parar a gravação pela notificação

- A edição geral mostra o estado da gravação na notificação do receptor.
  O botão de parada pertence a uma única gravação e continua válido quando
  chega o primeiro quadro. Encerrar ou substituir a gravação invalida a ação.
  A edição DE/AT mantém a gravação indisponível.
- O cenário `recording` testa a parada pelo sistema, a continuidade do
  receptor e a rejeição de uma ação antiga. Na API 22, também confere o
  título, a mensagem e as ações da notificação gerada. A exibição na
  interface de um Fire TV físico ainda precisa ser verificada.

### Transição de áudio nativo para URL/gravação e posição DLNA

- Antes de iniciar a mídia URL (inclusive reprodução local de gravações) o
  serviço exige o retorno de **ambos** os donos de saída: Surface/codec de
  vídeo e AudioTrack nativo. Silenciar a saída nativa não equivale a liberar
  o dispositivo de áudio, especialmente no Android 4.2.
- A solicitação de estacionamento acorda o worker de áudio sem limpar a fila.
  A liberação física é executada no próprio worker. O decodificador e o tap
  de PCM timestampado seguem ativos, sem recriar a saída enquanto estacionada;
  uma nova sessão de áudio continua podendo retomar a arbitragem. A saída
  nativa só é reativada depois de encerrar o player de URL. Uma troca cancelada
  não produz confirmação para o dono anterior, e uma liberação incerta não é
  tratada como concluída.
- O cenário de gravação da edição geral alimenta ALAC antes de abrir a
  gravação, exige AudioTrack nativo ativo antes da troca, saída nativa
  estacionada/sem AudioTrack durante o playback real de MKV e reprodução
  PCM nativa após o encerramento, sem substituir a sessão. Continua exigindo
  verificação independente de H.264/PCM, exportação e remoção do arquivo.
  A edição DE/AT permanece restrita: nenhuma gravação deve ser criada.
- O player de URL publica também mudanças de posição confirmadas pelo
  demuxer. No DLNA, uma consulta direta do estado do player não prova que o
  remetente recebeu a informação. O cenário faz Seek pausado de 1,250 s,
  verifica o valor local com tolerância de 100 ms e espera a convergência
  de `RelTime` e `AbsTime` para `0:00:01` em SOAP real. O formato UPnP
  da edição atual trunca os milissegundos, portanto um teste de uma posição
  de 999 ms não pode exigir a string de 1 segundo.
- Essas evidências são obrigatórias no gate API17/API22 apropriado. Os
  testes JVM isolados verificam confirmação, cancelamento, falha de liberação
  e despertar da fila. A ausência de sobreposição reduz um risco do
  áudio no Dalvik; **a eliminação do crash de plataforma não está comprovada**
  até o novo CI e o hardware físico.

### Reprodução nativa de URL e legendas na matriz automática

- `url_service` testa a seleção da velocidade em pausa, a devolução do foco,
  a importação de legendas e a disputa pelo áudio entre os players. Após
  Voltar, erro HTTP 404 e Stop, exige o fechamento do player e a liberação
  do serviço antes de iniciar outro vídeo. A conexão RTSP original precisa
  responder a cada etapa. O Stop é testado com o vídeo pausado para excluir
  o encerramento natural do arquivo.
- `native_url` inicia com ALAC em uma saída nativa ativa, confere sua
  liberação durante o MP4 e a disponibilidade após Stop. Também testa HLS
  direto, AAC, o canal reverso FCUP e a interrupção durante uma carga.
  Cada sequência ALAC anuncia o formato uma vez para preservar a fila.
- A matriz de desenvolvimento passa de 56 para 64 execuções, com os dois
  cenários nas APIs 17 e 22 de cada edição. Os resultados anteriores
  conservam o total original. A inclusão na matriz não comprova aprovação.

### Oferta de codecs e PCM de entrada

- As opções avançadas usam as mesmas chaves `alac_enabled` e `aac_enabled`,
  com ALAC desligado e AAC ligado por padrão, como na edição atual. As
  alterações reiniciam a sessão e preservam a preferência independente de
  anúncio de áudio. O probe isolado continua habilitando ambos os codecs.
- A implementação legada agora inclui o formato de entrada `ct=1`:
  PCM16 little-endian, 44,1 kHz, estéreo intercalado. O formato foi
  conferido no renderer da dependência UxPlay fixada em
  `df67c212a433cf6dda3676dd40c097900d24e645`, não deduzido do TXT.
  O decoder não depende de MediaCodec/FFmpeg para PCM, usa o mesmo
  TimelineBuffer, tap timestampado e AudioTrack dos outros codecs. O
  limite é de 4.096 quadros por pacote; pacotes com amostras incompletas
  ou além desse limite não envenenam a fila. O JNI também valida limites,
  endian, sinal e timestamp; pacotes curtos completos são válidos.
- O TXT RAOP `cn` oferece PCM e AAC (`0,2,3`), todos (`0,1,2,3`),
  PCM e ALAC (`0,1`) ou só PCM (`0`). Os bits 18–21 acompanham a
  oferta. Só a opção independente de anúncio de áudio retira RAOP;
  os metadados, taxa de amostragem, canais e profundidade continuam
  anunciados quando RAOP está disponível. Isso controla a oferta, não
  bloqueia uma transmissão direta já suportada pelo decodificador.
- O código-fonte Android das edições atuais já anunciava `cn=0`, mas
  `audio_decoder.h` e `audio_engine.cpp` nesse momento só construíam
  decoders para ALAC/AAC. Portanto igualdade de anúncios não comprova
  PCM funcional nas edições atuais; esta alteração fica restrita ao
  runtime legado e não modifica o decoder das edições publicadas.
- Em API17/API22 nas duas edições, o cenário alterna AAC, ambos, ALAC,
  PCM sozinho, AAC restaurado e anúncio de áudio desligado. Exige
  mDNS real, ausência de RAOP durante toda a janela quando desativado,
  verificação de `/server-info` e captura binária de `GET /info`.
  Durante a oferta exclusiva de PCM, o JNI deve rejeitar entradas
  inválidas e recuperar a decodificação. Um fixture determinístico
  usa o callback nativo real, a fila, a timeline e um AudioTrack real
  com ganho de emissor silenciado. O gate independente exige todos
  os 4.352 quadros, ordem dos canais, cada amostra e os timestamps
  da captura. O teste de host percorre todos os valores PCM16 com UBSan
  e verifica a timeline real. Esses testes **não** substituem o
  estabelecimento de um stream PCM criptografado por um emissor
  físico no Fire Stick. A execução no CI e a prova física continuam
  pendentes; nenhum APK de loja foi produzido ou atualizado.

### Visualizador de fotos: memória, rede e cancelamento

- O visualizador mantém o layout, histórico, navegação, apresentação e
  propriedade do bitmap da versão atual. A cópia de código compartilhado
  agora substitui somente a função de carregamento HTTP, em vez de alterar
  o ponto de chamada da coroutine. Assim a rotina compartilhada
  `loadCancellablePhoto` continua responsável por reciclar um bitmap
  decodificado, mas não entregue devido a cancelamento.
- O carregador legado usa HTTP(S) com TLS compatível com API17 e valida
  cada redirecionamento (até cinco requisições; sem credenciais na URL
  nem esquemas de arquivos locais). O código Java chama os próprios
  cálculos de memória da versão atual, expostos na cópia gerada: limite
  de entrada de um quarto da heap disponível, até 16 MiB, e reavaliação
  da heap após ler o conteúdo. As dimensões amostradas por potências
  de dois devem caber em 3840×2160 e no orçamento ARGB_8888. Em Dalvik,
  também se verifica o tamanho realmente alocado; falta de memória
  vira erro de foto em vez de crash quando possível.
- Não se escreve mais um arquivo temporário de mídia no cache, nem na
  edição geral nem na DE/AT. A foto recebida existe apenas em memória
  e é reciclada ao cancelar, substituir ou fechar o visualizador.
- O cenário DLNA agora exige HTTP real, redirecionamentos, limite
  declarado/streaming, conteúdo inválido, heap insuficiente antes e
  depois do download, pixels e dimensões amostrados, cancelamento
  depois de decodificação real e ausência de cache temporário. A
  evidência é obrigatória nas duas APIs e edições. A validação local
  dos gates não substitui a execução Android.

### Evidência CI de regressão

O [CI 52366029131](https://github.com/HenriqueBuzin/buzin-cast/actions/runs/52366029131)
de `7ddd65b` aprovou os 64 cenários das prévias. Nas quatro combinações de
edição e API, a instrumentação confirmou a capa antes do título, a abertura
dos controles no serviço de URL e no FCast, a posição por AirPlay, o zoom
por pinça simulada e a transformação da textura nos quatro modos de imagem.

| Edição | API 17 | API 22 | Testes unitários do Gradle | Lint |
| --- | --- | --- | --- | --- |
| Geral | 16/16 | 16/16 | 228/228 | 0 erros, 52 avisos |
| DE/AT | 16/16 | 16/16 | 228/228 | 0 erros, 52 avisos |

Os dois ZIPs conferiram com os SHA-256 informados pelo GitHub e o verificador
local reproduziu os 32 resultados de cada edição. Nenhum teste unitário foi
ignorado. Os dois avisos novos de Lint são o construtor de `LegacyVideoTouch`
para ferramentas de layout e a formatação da porcentagem de zoom.
Continuam pendentes a comparação em aparelhos físicos, os testes com
emissores reais e a migração sobre APKs publicados com assinatura válida.

O [CI 52357148334](https://github.com/HenriqueBuzin/buzin-cast/actions/runs/52357148334)
de `39fb07c` aprovou 32 cenários por edição nas APIs 17 e 22, incluindo
volume, FCast, vídeo nativo e o serviço de URL. Os 214 testes unitários de
cada edição passaram sem testes ignorados. Os arquivos das duas edições
conferiram com os hashes do GitHub e a reexecução do verificador reproduziu
os 64 resultados. Os testes de ocultação da faixa e de capa sem título
foram acrescentados depois dessa execução.

O [CI 52352625426](https://github.com/HenriqueBuzin/buzin-cast/actions/runs/52352625426)
de `ae61674` aprovou 24 dos 28 cenários da edição geral e 26 de 28 da DE/AT.
Cada edição passou nos 207 testes unitários. Em `controls`, a geral marcou
48% na API 17 e 49% na API 22 com a barra pressionada após o movimento até
o centro. A DE/AT marcou 48% nas duas APIs. A medição antecede a resposta
RTSP e não explica sozinha os comandos adicionais de execuções anteriores.
Em `fcast`, a edição geral excedeu o tempo de espera pela posição central
do vídeo pausado nas duas APIs. O log não registrou a posição atingida.

O gesto de teste nas duas barras agora termina com um movimento de um pixel.
Antes de soltar, exige 50% na tela e registra as coordenadas se houver desvio.
O teste de volume mantém a contagem exata de comandos DACP. O teste FCast
mantém a tolerância de 250 ms na posição do player e na resposta ao emissor,
com diagnóstico do estado do player em caso de expiração.

O [CI 52310305060](https://github.com/HenriqueBuzin/buzin-cast/actions/runs/52310305060)
de `fb7e6a5` aprovou 26 de 28 cenários da edição geral e 27 de 28 da DE/AT.
Cada edição passou nos 205 testes unitários, sem testes ignorados.
As falhas ficaram em `controls`, nas APIs 17 e 22 da geral e 22 da DE/AT.
Os registros apontaram a verificação dos comandos DACP com volumes
independentes, sem identificar a etapa que gerou a divergência. O commit
`ae61674` verifica o alvo durante o arrasto, aguarda a fila DACP em cada
etapa e registra os comandos observados. A busca por posição, o título,
a gravação e os metadados passaram nas quatro combinações. O teste das
opções de velocidade e silêncio foi acrescentado depois dessa execução.

O [CI 52303854322](https://github.com/HenriqueBuzin/buzin-cast/actions/runs/52303854322)
do commit `f4ed68c` aprovou 24 cenários por edição nas APIs 17 e 22,
incluindo descoberta e retorno do segundo plano. Cada edição também
passou nos 178 testes unitários, sem falhas ou testes ignorados. A
reexecução do verificador desse commit nos artefatos das duas edições
reproduziu os relatórios originais. As 38 respostas RTSP examinadas por
edição mantiveram a identidade AirPlay dentro de cada instalação.
Os cenários de configurações externas e metadados, as barras de volume
e a troca de título por URL foram acrescentados depois dessa execução.

No CI 52295917345 a edição DE/AT aprovou 24 cenários e a geral aprovou
23. As duas passaram nos 175 testes unitários por edição. As medições
de API22 indicaram `automatic` e `decoded_native_main`. A edição geral
gravou HEVC pela sessão nativa (`native_session`) e a DE/AT manteve
`restricted_disabled`. A API17 registrou `unsupported_api`.
A única falha foi `api17/discovery` da geral, na segunda transição para
segundo plano, antes de enviar o RTSP com abertura automática habilitada.
O log mostra o segundo `moveTaskToBack` e o teste expirou esperando
`onStop`. O cenário agora usa a tela inicial do Android, verifica o foco
e o vínculo da Activity antes da transição e exige perda do foco, parada
da Activity e desligamento do observador antes de conectar. A abertura
por RTSP recuperou o foco na mesma instância do serviço no CI 52303854322,
que também aprovou os testes de Wi-Fi opcional.

O CI 52290263083 do commit `16e38e8` passou nas duas edições. Os artefatos
verificados registram 22 cenários e 168 testes unitários por edição, sem
falhas ou testes pulados. A API17 registrou `unsupported_api` e a API22
registrou `decoded_cropped_main` para a prévia local e a recepção relay.
Esse resultado antecede os testes do canal autenticado, a nova opção H.265,
a recuperação nativa e os ajustes para TVs sem serviço Wi-Fi.

No run 51964197983, os dois jobs falharam antes dos emuladores em
`syncSharedTransport`, agora no guard da foto. A mudança paralela
8edcdce moveu o carregamento para `loadCancellablePhoto`; o vínculo
anterior procurava a expressão antiga `withContext { loadPhoto(...) }`.
A substituição na fronteira do carregador, a revisão do hash da função
HTTP e os checks da fonte gerada mantêm a segurança do gate sem perder
a reciclagem do bitmap. O build e os novos cenários ainda precisam
passar no CI.


No run 51963436902, os dois jobs (Geral e DE/AT) falharam na compilação
em `syncSharedTransport`, antes de qualquer emulador. A mudança paralela
3160733 tornou a fila de relay mutável e criou uma fila por sessão para
que um worker anterior não consuma pacotes da nova sessão. O binding
legado agora substitui **ambas** as filas por `LegacyRelayQueue`, mantendo
o limite de 120 pacotes/8 MiB, a troca de propriedade, a criptografia
nativa e os recursos da edição legada. O guard estrutural verifica as
duas construções tanto na fonte quanto na saída gerada. O cenário relay
também exige uma fila nova e limitada por bytes no sender autenticado.
O novo build e os cenários precisam ser confirmados no GitHub.


No run 51956406833, a edição geral passou os 14 cenários anteriores e
DE/AT passou 13 de 14. A falha de FCast em API17 foi localizada no
`LegacyFcastScenario` ao decodificar um cabeçalho interrompido por EOF no
teste de encerramento de um frame recebido incompleto. O teste agora exige
EOF/reset de transporte dentro do prazo, remoção do cliente anterior e
handshake/ping de um novo cliente; não aceita um socket mantido aberto.
A correção ainda precisa passar no CI, assim como os novos cenários.
No run 51957860448, a edição DE/AT não chegou a compilar por falha na
resolução do plugin Gradle Kotlin 2.4.21; a edição Geral concluiu o job
com sucesso em ambas as APIs. Não é
evidência de regressão funcional nem aprovação da edição regional.

No run 51959666239, o relatório da edição DE/AT localizou a falha de API17
em `LegacyDiscoveryScenario.returnToApp`: a Activity original não voltou
ao primeiro plano após o teste de abertura desativada. O log do Android
registra dois START com as flags antigas, sem uma nova exibição. O retorno
manual agora segue o Intent de launcher usado pelo teste de relé, acompanha
a Activity realmente retomada e exige que ela esteja ligada ao mesmo
serviço. A abertura automática continua sendo testada por RTSP real com
o app em segundo plano, não por chamada direta da Activity. A correção
precisa ser confirmada no CI.

No mesmo run 51959666239, a edição geral falhou em descoberta API17 pelo
mesmo retorno de Activity; também falhou em gravação API17
(`AudioTrack`, abort do Dalvik após duplo estouro de pilha ao inicializar
uma thread nativa) e em DLNA API22 (`Position was not exposed to sender`).
Esses logs motivaram a transição física de saída e o teste de posição
descrito acima. Não demonstram que a sobreposição foi a única causa do
abort nem distinguem atraso de publicação de arredondamento na falha SOAP.
A nova validação deve provar os comportamentos sem aceitar crash ou
posição incorreta.

A aprovação de lançamento também exige o [gate independente](LEGACY_RELEASE_GATE.md).
