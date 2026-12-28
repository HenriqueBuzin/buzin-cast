# Buzin Cast para Vega OS

Port separado com SDK oficial 2.0.13986, React Native 0.83 e integrações C++23.
As duas edições exigem Vega OS 2.0 no build padrão.
Identidade geral `com.buzincast.tv`, com logo e ícone aprovados.

## Identidade visual

As edições geral e DE/AT (sem download e gravação) usam a mesma identidade
**BUZIN Cast**: laranja `#FC4914`, grafite `#1A1A1A`, ícone externo com duas
órbitas e duas ondas, banner externo com três órbitas, símbolo interno B
simplificado e assinatura oficial Buzin Solutions® no Sobre. Os perfis 1.1,
1.2 e 2.0 compartilham esses recursos e a interface React Native.

Em **Configurações → Tema**, os modos Claro, Escuro e Automático (sistema)
usam os mesmos papéis de cor do Fire OS. O tema é salvo no dispositivo em
`/data/appearance-theme`, sem alterar a sessão do receptor; Automático segue
o modo informado pelo sistema, usando escuro caso o aparelho não o informe.
Controles sobre o vídeo mantêm contraste apropriado ao conteúdo. A política
regional de mídia permanece independente da aparência. Ver [identidade visual](../docs/BRAND.md).

## Iniciar o receptor

Em **Receber → Iniciar · Buzin Cast**, a TV recebe música, espelhamento
e vídeos por link via AirPlay com o mesmo nome, porta e PIN. Selecione
a TV na saída de áudio, no player de vídeo ou em **Espelhar a Tela**.
O vídeo por link oferece pausa, busca e velocidade de reprodução. Quando
há legendas compatíveis, você pode selecioná-las na TV. Ao parar o
vídeo pelo emissor, a TV volta a aguardar uma transmissão.

O espelhamento usa H.264 por padrão. Em **Configurações → H.265 (HEVC)**,
você pode oferecer H.265 ao celular na próxima sessão. A escolha fica
salva nas duas edições. O receptor principal e o atalho de espelhamento
só oferecem H.265 quando a TV confirma que aceita a resolução e a taxa
de quadros escolhidas. O H.264 continua disponível. O suporte a H.265
é experimental para vídeo de baixa latência sem quadros B.

Durante a música, a TV
mostra a faixa, a capa e o progresso quando o emissor envia esses dados.
O progresso acompanha o relógio da reprodução entre as atualizações do emissor.
**Volume do app** ajusta só a música no Buzin Cast. Se o aparelho de origem
aceitar comandos por DACP, aparecem **Volume de origem** e os botões de
reprodução. Toque ou arraste na barra e solte para confirmar. No controle
da TV, use as setas horizontais para ajustar em passos de 5 pontos percentuais
e as verticais para mudar de controle. O nível de origem pode variar em
passos diferentes, conforme o aparelho.
Com o app aberto, encerrar a música faz a TV voltar a aguardar a próxima transmissão.

Para continuar ouvindo ao apertar **Home**, ative **Configurações → Áudio
AirPlay em segundo plano**. No receptor principal, o app mantém a sessão
de música e suspende DLNA, FCast e Cast V2. Ao voltar, os protocolos
selecionados são reativados. Se o emissor encerrar a sessão enquanto o
app estiver oculto, o receptor fecha. Sem música, **Home** fecha o
receptor principal mesmo com a opção ligada.

No receptor principal, **Parar vídeo**, **Voltar** e a tecla de mídia
**Parar** encerram o vídeo por link e deixam a TV pronta para a próxima
transmissão. Isso vale para AirPlay, DLNA, FCast e Cast V2. Se o seletor
de velocidade ou a tela cheia estiver aberto, **Voltar** fecha primeiro
essa tela. Quando a TV estiver aguardando, use **Parar** ou **Voltar**
para desligar o receptor e retornar à opção escolhida no menu.

Em **Configurações**, na seção **AirPlay na próxima sessão do receptor principal**,
escolha como o Buzin Cast aparece para quem transmite. As três opções
começam ligadas. As alterações ficam salvas para a próxima vez que você
iniciar o receptor, inclusive se ele abrir automaticamente.

- **Vídeo** permite enviar links de vídeo. Desligar essa opção também
  impede que um emissor pareado inicie um vídeo direto ou por HLS.
- **Espelhamento** mostra o receptor na lista de telas. Quando oculto,
  o receptor também deixa de oferecer H.265. A preferência de H.265 fica salva.
- **Áudio** mostra o receptor como saída nos apps de música. Ocultar essa
  saída preserva o som do espelhamento.

O receptor oferece AAC por padrão. Ative ALAC se precisar desse formato.
Para trocar de AAC para ALAC, ligue ALAC antes de desligar AAC. Mantenha
ao menos um dos dois ligado. Os atalhos individuais mantêm suas próprias
opções. Para encerrar todas as conexões, use **Parar** na tela de espera.

Em **Configurações → Receber transmissão**, ative os protocolos opcionais que desejar
usar junto com o AirPlay. DLNA, FCast e Cast V2 começam desligados.
A seleção fica salva neste dispositivo e vale a partir da próxima sessão.
Se a inicialização automática estiver ligada, abrir o app inicia também os
protocolos selecionados. A retomada de áudio em segundo plano tem prioridade.

O PIN do AirPlay protege a música, o vídeo por link e o espelhamento nessa tela. DLNA, FCast
e Cast V2 têm controles de acesso próprios. Use uma rede de confiança
e habilite a aprovação de conexões para decidir quais emissores podem
conectar. O app identifica cada pedido pelo protocolo e pelo emissor.
A tela de espera informa quais serviços iniciaram e quais falharam.

Os receptores compartilham um reprodutor. Ao iniciar outro vídeo ou foto
por DLNA, FCast ou Cast V2, o controle anterior perde acesso à reprodução.
Música e espelhamento AirPlay em andamento têm prioridade. A consulta de um
dispositivo à TV e a exibição do PIN não interrompem um vídeo.

Os atalhos individuais continuam disponíveis. Para aguardar uma conexão
de áudio em segundo plano ou receber uma Retransmissão Buzin, use o atalho
correspondente em **Receber**. A edição DE/AT não oferece gravação.
O atalho **AirPlay por URL** aceita conexão manual sem PIN e sem anúncio
na rede. Use o receptor principal para exigir pareamento.

Para conferir a sessão conjunta em um VVD isolado, execute os comandos
na raiz do projeto. A partir do teste de toque, use Appium com o driver Kepler.
Inclua a pasta de `vda` no PATH do servidor e desative o registro das respostas
para manter o PIN em memória. Os testes com pareamento requerem o pacote Python
`cryptography`. Instale FFmpeg para os testes de HLS. Para a edição DE/AT,
passe o pacote regional e acrescente `--edition deat` aos comandos.

```sh
VPKG=vega/build/aarch64-release/buzincast_aarch64.vpkg
python3 tools/test_vega_receiver_hub.py --serial emulator-5554 --expect-os 2.0 --vpkg "$VPKG"
python3 tools/test_vega_touch.py --serial emulator-5554 --expect-os 2.0 --vpkg "$VPKG" --receivers
python3 tools/test_vega_touch.py --serial emulator-5554 --expect-os 2.0 --vpkg "$VPKG" --airplay-advertisement --output build/vega-airplay-options
python3 tools/test_vega_hub_audio.py --serial emulator-5554 --expect-os 2.0 --vpkg "$VPKG"
python3 tools/test_vega_hub_url.py --serial emulator-5554 --expect-os 2.0 --vpkg "$VPKG"
python3 tools/test_vega_hub_url.py --serial emulator-5554 --expect-os 2.0 --vpkg "$VPKG" --reverse-hls --output build/vega-hub-reverse
```

O teste conjunto verifica os quatro serviços no mesmo processo, a troca
de FCast para Cast V2 e a rejeição da pausa pelo controlador anterior.
Também verifica **Voltar** durante um vídeo Cast V2, uma pausa no FCast
e uma reprodução DLNA. Use `--media-stop` para repetir com a tecla
de mídia **Parar**. Uma última ação de **Voltar** na espera deve fechar
os quatro serviços. Use o pacote e o valor de `--expect-os` correspondentes
à imagem do simulador.

O teste `--airplay-advertisement` muda as opções por toque e pelo controle,
reabre o app e confere os registros de descoberta em `/info`. Ele cobre
o padrão, os dois formatos juntos, cada modalidade isolada e as três
ocultas. O pareamento continua obrigatório. O teste restaura as opções
anteriores ao terminar. Acrescente `--mirror-hevc` para testar também
a preferência H.265.

O teste de música confere a exigência de PIN, a negociação AAC-LC, o volume,
a troca de títulos DMAP, o retorno à espera e a conexão de áudio para
espelhamento com ALAC na mesma porta. Use `--auto-start` para testar a abertura
automática e `--dacp-probe vega/build/aarch64-release/bin/buzin-dacp-sender-probe`
para conferir o toque em Próxima e a tecla de reproduzir ou pausar no controle.
Com o mesmo emissor de teste, acrescente `--volume` para verificar arrasto,
foco nas setas, ajustes sucessivos com confirmação, recusa e recuperação.
Use `--background` para conferir a pausa dos protocolos opcionais, a
tecla Reproduzir/Pausar fora do app e a retomada da mesma sessão na volta.

O teste de vídeo usa MP4 direto no 2.0 e HLS direto no 1.x. Confere a troca
de vídeo e a remoção da fila. Com `--reverse-hls`, o emissor entrega as
listas HLS pelo canal de retorno. Os dois cenários comparam a posição
informada ao emissor com a do player e verificam a volta à música na
mesma porta. Acrescente `--local-stop` para parar o vídeo pelo controle,
testar comandos atrasados e iniciar outra transmissão. No modo direto,
o segundo vídeo também é interrompido por toque. Com `--reverse-hls`,
um novo par de conexões autenticadas assume a reprodução. Ainda falta
validar o pareamento com iPhone e Mac reais.

No teste `test_vega_hub_url.py`, use `--advertise video` para repetir
a reprodução com áudio e espelhamento ocultos. Com `--advertise audio`,
o emissor pareado deve receber uma recusa para vídeo direto e canal
reverso, sem baixar mídia. O teste negocia música na mesma porta em
ambos os casos. A visibilidade no menu de um dispositivo Apple requer
uma verificação separada na rede local.

Para conferir o envio de pacotes e o relógio
do reprodutor nativo, execute `tools/test_vega_msse.py` com `--rtp` e o
executável `buzin-msse-probe` da mesma compilação. Em cada ciclo, o teste
confere se o reprodutor nativo recebe o ganho integral, metade, silêncio
e o ganho integral novamente. A medição do som nos alto-falantes e a
validação com um emissor Apple e uma TV física continuam separadas.

No Vega OS 2.0, o teste de FCast e Cast V2 usa o MP4 de demonstração do app. As imagens 1.1 e
1.2 recusam MP4 por HTTP local, então o teste usa FFmpeg para empacotar
o mesmo vídeo em HLS sem recodificação. Os dois controladores recebem URLs
distintas. O teste exige que cada um carregue sua própria lista e o primeiro
segmento. Use `--media hls` para repetir esse caminho no 2.0.

## Estado verificado em 19 de novembro de 2026

- VPKGs release ARM64, ARMv7 e x86_64 compilados e aprovados na validação ABI.
- Aplicativo instalado e executado no VVD ARM64; controle, foco, páginas de
  estado/mídia/Sobre e Voltar verificados, incluindo revisão visual do macOS.
- Sockets TCP/UDP, bind de rede e adesão multicast testados no sandbox.
- Fontes compartilhadas UxPlay, libplist, llhttp e PlayFair compiladas com
  OpenSSL 3.5.9 LTS. Parser RTSP fragmentado, rejeição de mensagem inválida e
  vetor AES-CTR NIST aprovados. Os modos AirPlay usam a sessão UxPlay nativa.
- Página Mídia consulta o módulo público Vega Media Descriptor: o VVD informou
  zero resultados H.264/HEVC e um AAC. Lista vazia também pode indicar erro da
  consulta; esses números não comprovam reprodução ou capacidades de TVs físicas.
- Reprodução local com VideoPlayer/superfície nativa: amostra H.264/AAC de oito
  segundos incluída no pacote. Imagem visível, pausa/retomada, fim da amostra,
  reabertura e liberação no segundo plano passaram no VVD. Som audível e
  sincronismo com emissores físicos ainda não foram medidos.
- Lint sem avisos, TypeScript e 84 testes Jest passaram.
- FCast v2 experimental aceita um controlador na porta TCP 46899 e anuncia
  `_fcast._tcp.local` com TXT `v=2` e `appName=Buzin Cast`. Lint, TypeScript e
  build Release das três ABIs passaram após a integração. A descoberta ainda
  não foi observada em runtime nesta sessão.

O teste `tools/test_vega_fcast.py` passou no VVD ARM64 com HTTP e cabeçalhos
personalizados, posição inicial, pausa, busca, volume, velocidade, retomada,
Stop e fechamento pelo controle. A política HTTP do manifesto permite URLs
escolhidas pelo emissor; a validação do protocolo limita esquemas a HTTP(S).
HLS e DASH locais também passaram no VVD ARM64 pelo MSE. Descoberta e
recepção com emissores físicos, streams ao vivo e troca de qualidade ainda
precisam de validação.

Ao reproduzir mídia por URL, o Vega faz até três novas tentativas em
falhas transitórias de rede. A tela mostra **Reconectando**, e a reprodução
retoma da posição anterior quando a origem volta a responder. Voltar ou
parar a mídia cancela as tentativas.

**Configurações → Recuperar após queda de rede** vem ativada e controla
as novas tentativas de reprodução por URL e a republicação de AirPlay,
FCast e Cast V2 quando a rede volta. A escolha é salva para a próxima
vez que o app abrir.

AirPlay por URL passou no VVD ARM64 com MP4 HTTP, posição inicial, relógio
avançando, pausa, busca, retomada, Stop e liberação ao Voltar. O atalho individual fica em
**Receber → AirPlay por URL**, por conexão manual em porta dinâmica,
sem descoberta ou PIN. O modo também reproduz HLS sob demanda quando o
emissor entrega as playlists pelo canal reverso do AirPlay. A validação
com iPhone e Mac segue pendente. Identidade e chave ficam no sandbox.

**Receber → AirPlay por URL → Baixar vídeo** salva mídia sob demanda em
MP4. Preserva as faixas compatíveis, converte vídeo VP8 para H.264 e áudio
Vorbis ou Opus para AAC-LC quando necessário. **Mídia → Biblioteca de
downloads** reproduz, exporta e exclui os arquivos salvos.

O nome do receptor pode ser editado em Configurações e é preservado no sandbox.
Ele será usado no próximo anúncio FCast, AirPlay, DLNA ou Cast V2.

**Configurações → Calibrar bordas** mostra quatro guias com a mesma margem
usada na reprodução. No controle, esquerda amplia a imagem e direita reduz.
Soltar OK salva a margem. Voltar ou Cancelar descarta o rascunho. Os botões
também aceitam toque, e o foco volta a **Calibrar bordas** ao fechar a tela.

O menu permanece visível nas páginas de consulta/configurações e mantém a
seleção destacada enquanto o foco está no conteúdo. Voltar restaura o último
item no início. Os botões solicitam foco nativo na ativação concluída. No
VVD 2.0, navegação pelo controle e toques conservaram a seleção ao voltar.

O modo **Receber → Áudio AirPlay** encaminha callbacks UxPlay a um
worker nativo para ALAC de 16 bits (352), AAC-LC (960/1024) e AAC-ELD
(480/512), estéreo/44,1 kHz, com fila limitada, flush e volume/mudo. ALAC usa
FFmpeg/PCM e uma sessão própria de foco; AAC usa MSSE.
No VVD passaram áudio injetado, controles/vida útil por RTSP e o ensaio de
desenvolvimento RTP/UDP com AES-CBC, NTP, duplicatas e liberação das portas.
Esse ensaio usa chaves públicas de teste. A descoberta usa `_raop._tcp.local`,
e a tela oferece conexão manual pela porta da sessão. Quando o emissor oferece
DACP, o controle da TV pode reproduzir, pausar, trocar de faixa e ajustar o
volume. A tecla **Reproduzir/Pausar** do Fire TV também funciona com o áudio
em segundo plano quando essa opção está ligada. Esses comandos passaram
com um emissor de teste no VVD. Negociação
completa e emissores Apple reais ainda precisam de validação.

Com um vídeo aberto, a tecla **Reproduzir/Pausar** também funciona na amostra
local, na biblioteca e em AirPlay por URL, DLNA, FCast e Cast V2. A pausa e a
retomada são refletidas no estado consultado pelo emissor.

No atalho individual de áudio, **Configurações → Áudio AirPlay em segundo plano**
mantém o receptor ativo ao apertar Home, mesmo aguardando um emissor.
Se o Vega encerrar o processo, abrir o app novamente restaura
o receptor e permite ao emissor reconectar. Use **Desativar e voltar** para
encerrar o receptor e limpar a retomada.

O modo **Receber → Espelhamento AirPlay** gera um PIN de quatro
dígitos ao abrir. O receptor anuncia `_airplay._tcp.local` e
`_raop._tcp.local`, exige pareamento e verificação da chave e encerra o
anúncio ao sair ou ir para segundo plano. A saída mantém o vídeo em
H.264 ou H.265 e o áudio em AAC, com conversão de ALAC quando necessário.
No VVD, os testes verificaram anúncio e
encerramento, bloqueio de comandos sem PIN e transporte criptografado
com amostras sintéticas. Ainda faltam testes de descoberta, pareamento e
reprodução com um emissor Apple em aparelho físico.
O espelhamento também abre quando o emissor começa com uma imagem
parada e áudio.

No Vega 1.1 e 1.2, a prévia pode manter a imagem quando o emissor deixa
de enviar vídeo durante a sessão e continua enviando áudio. Esse tratamento
é limitado a H.264 progressivo com CAVLC, uma referência e cabeçalhos
compatíveis. O app preserva a sequência original na gravação e no envio
por Relay. Outros formatos seguem o caminho normal do player.

Para reproduzir o teste, rode `tools/test_vega_relay.py` com
`--app-receiver --static-middle`, Appium na porta 4723 e os argumentos
`--serial` e `--vpkg` do simulador. O emissor sintético interrompe a imagem
por 5,4 segundos e retoma com um quadro que depende da imagem anterior.
O teste acompanha o relógio do player durante a pausa e depois da retomada.
Use `--static-first` para verificar a espera pela segunda imagem.

**Receber → DLNA** permite enviar mídia HTTP(S), consultar
estado e posição, pausar, buscar, retomar, parar e ajustar volume ou mudo.
A descoberta SSDP e os comandos passaram no VVD com um MP4. O receptor
também abre JPEG e PNG de até 16 MiB e cerca de 25 megapixels. Emissores
inscritos recebem notificações GENA de transporte, volume e mudo.
**Configurações → Aprovar conexões dos receptores** ativa a
confirmação na TV. Cada protocolo mantém sua aprovação por cinco
minutos ou até fechar o receptor. O espelhamento AirPlay também
continua exigindo PIN. A validação em aparelho físico está pendente.

**Receber → Cast V2** anuncia `_googlecast._tcp.local` e
aceita um controlador por TLS na rede local. O receptor experimental
aceita mídia por URL HTTP(S), pausa, busca, retomada, Stop, volume e mudo.
A chave e o certificado autossinado são gerados no sandbox. Quando a
aprovação na TV está ativada, ela antecede a negociação TLS. O modo atende
clientes que aceitam o receptor experimental. Apps oficiais do Google Cast
que exigem autenticação de dispositivo precisam de um receptor certificado.

Durante a reprodução por URL ou da amostra local, **Importar legenda**
exibe um endereço HTTP temporário.
Abra o endereço no navegador de um aparelho na mesma rede e selecione um
arquivo SRT ou WebVTT em UTF-8 de até 2 MiB. A legenda acompanha o relógio
do vídeo e pode ser desligada pelo controle. Cada importação aceita um
arquivo e fecha ao cancelar, sair do vídeo ou após dois minutos. O arquivo
fica em memória durante a sessão.

Em **Receber → Espelhamento AirPlay**, use **Gravar espelhamento**
para começar no próximo quadro-chave. A edição geral salva o vídeo H.264
ou H.265 e o áudio compatível em MP4 no armazenamento privado do app.
**Mídia → Biblioteca de gravações** lista os
arquivos salvos, permite reproduzir e pede confirmação antes de excluir.
**Exportar** abre um endereço HTTP de uso único para baixar a gravação
selecionada no navegador de outro aparelho na rede local. O endereço
aceita o início do download por até dois minutos e fecha ao concluir,
cancelar ou sair da tela.

Em **Receber → Retransmissão Buzin**, o Vega mostra
um endereço IPv4, uma porta e um código de pareamento. Informe esses
dados na tela de retransmissão do Buzin Cast emissor na mesma rede.
O receptor aceita uma sessão autenticada com vídeo H.264 ou H.265 e áudio PCM
estéreo de 44,1 kHz. Voltar encerra a sessão.
Em **Espelhamento AirPlay → Retransmitir**, o Vega também envia o
espelhamento para outro Buzin Cast. A retransmissão mantém o formato
original, então as duas TVs precisam conseguir reproduzi-lo.
Informe o IP, a porta e o código
exibidos no receptor. O envio começa no próximo quadro-chave, com áudio
convertido para PCM. **Parar retransmissão** encerra o envio e a reprodução
local continua.

**Configurações → Perfil de espelhamento AirPlay** salva Padrão,
Cinema, Apresentação ou Jogos. O próximo receptor anuncia ao emissor a
resolução e o limite de quadros do perfil. O Vega consulta os modos
H.264 do dispositivo e usa 720p a 30 fps nos perfis personalizados
quando a consulta não confirma nenhum modo. Cinema e Apresentação
miram 80 ms de vídeo antes de abrir o player. Jogos usa 25 ms. Um
quadro estático pode aparecer sem esperar a próxima imagem.
Padrão, Cinema e Apresentação ajustam o buffer inicial de áudio à chegada
dos pacotes. Jogos usa 25 ms de áudio. O Padrão mantém 1080p a 30 fps.

## Ambiente e build

O bundle inclui Shaka/MSE para HLS/DASH experimentais no FCast e Cast V2. Os hooks de build preparam a versão fixada pelo script
`tools/prepare_vega_shaka.py`; precisam de Git, curl, Python 3.12+ e Java 21+.
A distribuição gerada fica em `vega/generated` e não é versionada.
Os hooks também preparam o UxPlay fixado com os patches Buzin numa cópia
isolada nessa pasta; inicialize os submódulos antes do primeiro build.


Use o nvm existente e o [SDK oficial Vega](https://developer.amazon.com/docs/vega/2.0/install-vega-sdk).
`.nvmrc` fixa Node 26.13.0 LTS; `package-lock.json` fixa as dependências.
O SDK gera as dependências do sistema conforme o intervalo do manifesto no VPKG.
Não substituir os runtimes internos do fornecedor. Uma instalação nova com
SDK/VVD e primeiros builds precisa de pelo menos 10 GiB livres.

```sh
vega sdk install 2.0.13986
vega sdk use 2.0.13986
cd vega
nvm install
nvm use
npm ci
npm run lint -- --max-warnings 0
npx tsc --noEmit
npm test -- --runInBand
vega project doctor
npm run build:app
vega virtual-device start
```

## Edições geral e DE/AT

`npm run build:app` gera a edição geral (`com.buzincast.tv`) com download,
gravação e as bibliotecas. Para a edição de Alemanha e Áustria, a partir da
raiz do repositório após `npm ci` em `vega/`:

```sh
python3 tools/build_vega_deat.py --build-number 2
```

O comando usa os mesmos fontes em uma pasta de build separada e gera os
VPKGs `build/vega-deat/buzincast_deat_<arquitetura>.vpkg`. Use `--target
aarch64` para compilar só a arquitetura do simulador ARM64. O identificador
da edição é `com.buzincast.tv.deat` e o componente é
`com.buzincast.tv.deat.main`. Essa edição oferece recepção e reprodução,
incluindo retransmissão ao vivo. Download, gravação e exportação de arquivos
da biblioteca são exclusivos da edição geral.

### ZIP de teste das duas edições ARM64

Com os SDKs de 1.1 e 2.0 instalados, use o mesmo número nas seis compilações.
O exemplo a seguir gera o build 72 a partir dos fontes locais.

```sh
python3 tools/package_vega_arm64.py --build-number 72
```

A saída é `build/Buzin-Cast-Vega-72-arm64.zip`. Cada nome indica a edição,
a versão de Vega e o número do build. Antes de substituir um ZIP existente,
o comando verifica o identificador do app, a arquitetura da biblioteca, os
recursos de gravação, a versão do sistema e o número de cada pacote. Ele
confere o conteúdo gravado com a lista `SHA256SUMS.txt` do ZIP.

Para reunir pacotes que já estão nas pastas padrão, acrescente
`--archive-only`. A opção `--output` troca a pasta que contém as seis
subpastas e recebe o ZIP. A verificação do pacote não identifica alterações
de código entre duas compilações com o mesmo número. Use os mesmos fontes
em toda a rodada e confira o ZIP contra os pacotes testados no VVD.

### Candidatos para Vega OS 1.2

Use o SDK 2.0.13986 na raiz do repositório para gerar os pacotes ARM64 de
teste. O comando grava o mínimo 1.2 no manifesto da pasta temporária.

```sh
python3 tools/build_vega_deat.py --edition general --os-min 1.2 --target aarch64
python3 tools/build_vega_deat.py --edition deat --os-min 1.2 --target aarch64
```

Os pacotes ficam em `build/vega-1.2-general/` e `build/vega-1.2-deat/`.
O VVD 1.2 reproduziu vídeos por AirPlay com uma URL HTTPS nas duas edições
e abriu a amostra local. Nessa imagem, o player exige HTTPS para URLs de rede.
[Resultados por versão](../docs/VEGA_OS_VERSIONS.md).

### Candidatos para Vega OS 1.1

Instale os SDKs 0.23.9221 e 2.0.13986 para gerar os candidatos com React Native
0.72. O build usa o SDK antigo para compilar e as definições de áudio e mídia
do SDK 2.0.13986 para gerar as ligações nativas.

```sh
python3 tools/build_vega_deat.py --edition general --os-min 1.1 --target aarch64
python3 tools/build_vega_deat.py --edition deat --os-min 1.1 --target aarch64
```

Os pacotes ficam em `build/vega-1.1-general/` e `build/vega-1.1-deat/`.
Para iniciar o VVD 1.1, selecione o SDK 0.23.9221 na pasta de testes e passe
`--expect-os 1.1` ao executar `tools/test_vega.py`.
[Resultados e limitações dos candidatos](../docs/VEGA_OS_VERSIONS.md#candidatos-react-native-072-para-os-11).

## Idioma da interface

As duas edições seguem o idioma do aparelho. Português do Brasil, inglês e
alemão cobrem os textos do Vega. Os demais idiomas do Fire OS têm o menu e
os rótulos compartilhados traduzidos, com inglês nos textos específicos do Vega.
Quando os rótulos do Fire OS mudarem, atualize o catálogo na raiz do repositório.

```sh
python3 tools/prepare_vega_locale.py
python3 tools/prepare_vega_locale.py --check
```

## Teste no simulador

Na raiz do repositório, com o VVD iniciado e o pacote compilado:

```sh
python3 tools/test_vega.py --serial emulator-5554 \
  --expect-os 2.0 --fullscreen \
  --vpkg vega/build/aarch64-release/buzincast_aarch64.vpkg \
  --output build/vega-media-checks
```

Com `--fullscreen`, o teste pausa a amostra local, abre a tela cheia pelo
controle e retrocede até o início. Depois de Voltar, exige a prévia pausada
em zero e confere que o vídeo retoma e libera a sessão ao sair. Acrescente
`--media-key` para pausar e retomar pela tecla de mídia do sistema.

Para verificar um candidato no VVD 1.2, use o SDK 0.24 para iniciar o
simulador e rodar o teste com `--expect-os 1.2`. Passe `--edition deat`
e o VPKG correspondente para verificar a edição regional.
[Como fixar o SDK por pasta](https://developer.amazon.com/docs/vega/2.0/sdk-manager).

Para repetir o ensaio AirPlay por URL no VVD:

```sh
python3 tools/test_vega_airplay_url.py --serial emulator-5554 \
  --vpkg vega/build/aarch64-release/buzincast_aarch64.vpkg \
  --output build/vega-airplay-url
```

No VVD 1.2, use `--https-fixture` com a URL HTTPS pública de um MP4 de teste
com pelo menos cinco segundos. Passe `--edition deat` para usar a edição
regional. Use `--reverse-hls` para exercitar a troca de playlists pelo
canal reverso e a reprodução dos segmentos sintéticos.

### Gestos e bloqueio do vídeo em tela cheia

Um toque mostra ou esconde o painel. Para vídeos com duração conhecida,
use os seguintes gestos sobre a imagem.

| Gesto | Ação |
| --- | --- |
| Dois toques no centro | Pausar ou retomar |
| Dois toques na esquerda ou direita | Voltar ou avançar dez segundos, se o vídeo permitir busca |
| Arrastar na horizontal | Procurar um trecho e conferir o horário de destino antes de soltar |
| Arrastar para cima ou para baixo à esquerda | Clarear ou escurecer o vídeo até o limite da imagem original |
| Arrastar para cima ou para baixo à direita | Aumentar ou reduzir o volume local até o nível definido pelo emissor |

Com o painel oculto, as setas esquerda e direita somam os saltos e mostram
a posição de destino. **Bloquear controles** impede os gestos de reprodução
e os saltos pelas setas. Para liberar, toque em **Desbloquear controles**
ou pressione OK. Se o botão estiver oculto, o primeiro OK o revela.
**Voltar** continua disponível. O bloqueio não interfere no emissor.

O brilho volta ao normal ao sair da tela cheia. O volume local acompanha o
vídeo ao voltar à prévia e em uma nova tentativa de rede. Outro vídeo começa
com o nível do emissor. O mudo do emissor tem prioridade. Os ajustes afetam
apenas o conteúdo do app.

### Enquadramento e zoom no vídeo

Na tela cheia, o botão de enquadramento alterna entre **Ajustar**,
**Esticar**, **Preencher** e **100%**. Ajustar preserva a imagem inteira.
Esticar ocupa a área disponível alterando a proporção. Preencher mantém
a proporção e corta as bordas que sobrarem. O último modo usa as dimensões
originais. Em vídeos com duração conhecida, junte ou afaste dois dedos
para variar o zoom entre 25% e 400% nos modos ajustáveis. Trocar de modo
desfaz o zoom. O modo **100%** mantém o tamanho original. Se o vídeo estiver
pausado, o reprodutor pode aplicar o novo enquadramento ao retomar.

O Vega 1.1 permite **Ajustar**, **Preencher** e **100%**. Nos modos
ajustáveis a pinça vai de 25% até o tamanho da janela. Essa versão
não oferece a interface que permite ao app esticar a imagem ou ampliar
uma região central. As legendas e a barra de controle mantêm o tamanho.

Para medir a imagem no VVD, use FFmpeg local e o Appium com o registro
das respostas desativado. O teste gera um vídeo 4:3 de 30 segundos e
mede a marca central em memória. No sistema 2.0 usa MP4. Nos sistemas
1.1 e 1.2 usa HLS local. Além da pinça, o roteiro testa o bloqueio, o toque
duplo e os arrastos. Compara a posição no emissor e no player, lê o ganho
registrado e mede a intensidade das cores na tela. O vídeo é silencioso.
Acrescente `--volume` para combinar o gesto com mudo e comandos do emissor.
Ajuste o pacote e a porta conforme o ambiente.

```sh
python3 tools/test_vega_airplay_url.py --serial emulator-5554 \
  --vpkg vega/build/aarch64-release/buzincast_aarch64.vpkg \
  --fullscreen-scale --appium-port 4723 --output build/vega-fullscreen-scale
```

O roteiro geral `tools/test_vega.py` recusa TVs físicas. Exercita o controle real, os oito resultados
nativos, consulta de mídia, Sobre/Voltar e repetição. Resultados e comandos ficam
no diretório indicado. Também verifica a amostra local, pausa/retomada,
fim, reabertura e segundo plano. Os relatórios do sandbox
`/data/network-probe.json`, `/data/media-capabilities.json` e
`/data/playback-state.json` guardam somente resultados, estados e segundos,
sem mídia ou endereços. O runner `build/<arquitetura>-release/bin/buzin-network-probe`
é um artefato separado e não integra o VPKG.

### Toque e foco no VVD

Inicie o Appium com o driver Vega e o `vda` do SDK correspondente ao simulador.
Use um servidor local na porta 4723 ou indique a porta com `--appium-port`.
O teste lê a árvore de acessibilidade pelo Appium e usa as coordenadas dos
botões para enviar toque, arrasto e comandos do controle pelo `inputd-cli`.
[Instalação do Appium para Vega](https://developer.amazon.com/docs/vega/2.0/appium-install).

```sh
python3 tools/test_vega_touch.py --serial emulator-5554 --expect-os 2.0 \
  --vpkg vega/build/aarch64-release/buzincast_aarch64.vpkg
```

Passe `--edition deat` para a edição regional. Para os candidatos 1.1 e 1.2,
use o SDK e o pacote correspondentes e ajuste `--expect-os`. O teste verifica
a seleção enquanto o foco muda, o arrasto sem ativação, a restauração do foco
com Voltar e a versão do sistema exibida em Sobre.

Acrescente `--mirror-hevc` para conferir a opção H.265, sua persistência
ao reabrir e o anúncio dos formatos ao celular.

### Conferir imagem em movimento no VVD

Use um simulador isolado, o Appium local com o registro de respostas
desligado e o FFmpeg no computador. Para testar a saída do receptor
nativo no player do Vega 2.0, execute na raiz do repositório

```sh
python3 tools/test_vega_local_video.py --serial emulator-5554 \
  --vpkg vega/build/aarch64-release/buzincast_aarch64.vpkg \
  --runner vega/build/aarch64-release/bin/buzin-msse-video-probe \
  --mirror --hevc --visual-check
```

Para usar a própria tela de retransmissão, execute no ambiente Python
com `cryptography` instalado

```sh
python3 tools/test_vega_relay.py --serial emulator-5554 \
  --vpkg vega/build/aarch64-release/buzincast_aarch64.vpkg \
  --app-receiver --hevc --visual-check
```

Remova `--hevc` para repetir com H.264. A comparação usa duas capturas
do VVD em memória, localiza as barras coloridas dentro da imagem e
compara os pixels com a amostra decodificada no computador. O relatório
registra os índices dos dois quadros e exige avanço visível. O teste
com `--transport-only` continua disponível no primeiro comando para
verificar apenas o transporte e o encerramento.

## Trabalho restante

Recepção com emissores reais, sincronismo e sessões longas precisam de
validação em Fire TV Vega física. Os testes de execução no simulador usam
ARM64. O build mantém o aviso de `dlopen` do OpenSSL. A auditoria npm das
ferramentas Amazon e a meta de cobertura global seguem pendentes.

A [retomada](../docs/VEGA_HANDOFF.md) registra resultados, limites e próximos
passos. O plano para Vega OS 1.0 a 2.0 está em
[versões em paralelo](../docs/VEGA_OS_VERSIONS.md). Consulte também [testes](../docs/TESTING.md) e
[dependências/licenças](../docs/DEPENDENCIES.md). Preservar os avisos em
`assets/raw/licenses` e os termos das ferramentas Amazon.
