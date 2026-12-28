# Vega OS 1.0 a 2.0 — versões em paralelo

Levantamento de 9 de novembro de 2026, no Mac arm64 / macOS 27.2, com Vega CLI
1.4.9. Alvo definido por Henrique: **Vega OS desde 1.0 até a versão mais
recente**, somente em Fire TV Stick, com edições com e sem download e
gravação. Compilação e validação em macOS ou Ubuntu nativo.

As edições geral e DE/AT usam os mesmos fontes da linha `vega/`. Os pacotes
padrão exigem Vega OS 2.0. O comando de compatibilidade gera candidatos para
Vega OS 1.1 ou 1.2 nas duas edições. Veja as
[instruções de build](../vega/README.md#edições-geral-e-deat).

## Matriz

| Vega OS | SDK disponível | React Native | Linha | Situação |
|---|---|---|---|---|
| 2.0 | 2.0.13986 | 0.83 | `vega/` | Ambas as edições executadas no VVD ARM64 |
| 1.2 | 2.0.13986 para compilar, 0.24.12112 para executar no VVD | 0.83 | AirPlay por HTTPS e mídia local no VVD. Player por URL exige HTTPS |
| 1.1 | 0.23.9221 para compilar e executar, 2.0.13986 para as definições IDL | 0.72 | `vega-rn072/` e fontes de `vega/` | Ambas as edições ARM64 passaram no diagnóstico e na reprodução local e por AirPlay HTTPS |
| 1.0 | Nenhum listado | Desconhecido | — | Bloqueado |

`vega sdk list-remote` lista do 2.0.13986 ao 0.21.4652 (setembro de 2025), o
mais antigo. As notas do SDK 0.21 já exigem OS 1.1. A documentação atual não
descreve OS 1.0. Não anunciar suporte a 1.0 sem SDK que compile e meio de testar.

Nas duas edições ARM64, o teste de toque e controle passou nos VVDs 1.1,
1.2 e 2.0. Um toque abriu Mídia e Sobre. Mover o foco com o controle e
arrastar preservou a seleção. Voltar restaurou o foco à opção aberta.
Sobre exibiu a versão do sistema de cada simulador.
[Como repetir o teste](../vega/README.md#toque-e-foco-no-vvd).

A calibração de imagem passou pelo controle e por toque na edição geral dos
três VVDs e na DE/AT do 2.0. Os ensaios verificaram o ajuste do rascunho, o
cancelamento, a gravação ao soltar OK, o retorno do foco a Configurações e a
reprodução local após a calibração.

## Gestos em tela cheia no build 72

As edições geral e DE/AT passaram nos seis testes de reprodução no
simulador ARM64. O teste começou com o vídeo pausado aos 3 segundos.
Os dois toques avançaram ou voltaram 10 segundos e um arrasto de 160 pixels
deslocou o vídeo em 8 segundos. A tabela mostra a posição do player em
segundos após cada gesto. O relógio do player e o do emissor AirPlay de
teste ficaram a menos de 0,4 segundo de cada destino.

| Vega OS | Edição | Toque bloqueado | Dois toques à direita | Dois à esquerda | Arrastar à direita | Arrastar à esquerda |
| --- | --- | --- | --- | --- | --- | --- |
| 1.1 | Geral | 2,99 | 12,99 | 2,99 | 10,99 | 2,99 |
| 1.1 | DE/AT | 2,99 | 12,99 | 2,99 | 10,99 | 2,99 |
| 1.2 | Geral | 2,99 | 12,99 | 2,99 | 10,99 | 2,99 |
| 1.2 | DE/AT | 2,99 | 12,99 | 2,99 | 10,99 | 2,99 |
| 2.0 | Geral | 2,98 | 12,98 | 2,98 | 10,88 | 2,98 |
| 2.0 | DE/AT | 2,98 | 12,98 | 2,98 | 10,88 | 2,98 |

O toque duplo no centro retomou e pausou o vídeo. Nas seis execuções,
o arrasto vertical reduziu o brilho do vídeo e o volume local de 100% para
90% e restaurou ambos. A conferência usou as cores da imagem e o ganho
registrado pelo player. O vídeo era silencioso. A saída de áudio e a
sincronia em uma Fire TV física ainda precisam de validação.

O roteiro usou HLS local no 1.1 e 1.2 e MP4 no 2.0. No 1.1, a pinça
permite reduzir a imagem e voltar ao tamanho da janela. O modo Esticar
e a ampliação além desse limite estão disponíveis no 1.2 e no 2.0.

[Como repetir o teste](../vega/README.md#enquadramento-e-zoom-no-vídeo) ·
[Código do build 72](https://github.com/HenriqueBuzin/buzin-cast/commit/2303ae911b29c5552da75439ac991c508d20dbdf) ·
[Verificação no GitHub](https://github.com/HenriqueBuzin/buzin-cast/actions/runs/52377040555)

## Por que são duas linhas

- O runtime React Native 0.83 só existe a partir do OS 1.2. Um app 0.83 não pode
  ter mínimo abaixo de 1.2; o menor `min` aceito nesse caminho é `1.2`.
- Cada pacote roda em um runtime definido pelas dependências
  `@amazon-devices/react-native-*`. O candidato 1.1 compila os mesmos fontes
  com a configuração e o lock para React Native 0.72 em `vega-rn072/`.
- OS 1.2 e 2.0 cabem em uma só linha pelo intervalo do manifesto.

## Espelhamento e retransmissão no Vega OS 1.x

Nos candidatos 1.1 e 1.2, o player recebe pelo Media Source Extensions o
MP4 fragmentado que o Buzin Cast gera para espelhamento AirPlay e
Retransmissão Buzin. O app só lê a saída da sessão atual e descarta trechos
já reproduzidos. Enquanto o emissor mantém o primeiro quadro, o player
avança com o áudio e retoma o vídeo quando chegam novos quadros. No 2.0,
o player lê a saída local pela URL do app.

O teste ARM64 na edição geral abriu a tela real de Retransmissão Buzin
nos simuladores 1.1 e 1.2. Com H.264 e áudio PCM sintéticos, o relógio
avançou antes de chegar o segundo quadro, continuou depois da retomada
do vídeo e o player foi liberado ao pressionar Voltar. O espelhamento
com um emissor AirPlay real e a validação física seguem pendentes.

Com Appium e o SDK do simulador em execução, repita com o VPKG
do candidato correspondente.

```sh
python3 tools/test_vega_relay.py --serial emulator-5554 --app-receiver --static-first \
  --vpkg caminho/do/buzincast_aarch64.vpkg
```

## Candidatos `vega/` para OS 1.2

O build de compatibilidade altera o mínimo no manifesto da pasta temporária
com `vega project update-manifest` e fixa `@amazon-devices/react-native-kepler`
em `4.0.0+rn0.83.0`. O módulo `PlayerSessionTypes` dessa versão fornece o enum
de erros que o player do OS 1.2 importa ao iniciar. Use o SDK 2.0.13986 para
compilar.

```sh
python3 tools/build_vega_deat.py --edition general --os-min 1.2 --target aarch64
python3 tools/build_vega_deat.py --edition deat --os-min 1.2 --target aarch64
```

O contrato do SDK para 1.2 inclui o runtime React Native 0.83, W3C Media
2.3.2 e Media Descriptor 1.1.17. O resolvedor aceitou as dependências atuais
e as revisões de correção da série 2.3. O build grava `IVega_1_2` em
`needs.module` e `IVega_2_0` em `wants.module`. Examine o manifesto dentro do
VPKG para conferir essas entradas.

Antes do ajuste de dependência, os VPKGs das duas edições com mínimo 1.2
passaram na validação do SDK em ARM64, ARMv7 e x86_64. No VVD 2.0 ARM64,
a edição geral passou em `tools/test_vega.py`.
A DE/AT passou no diagnóstico, na reprodução local e em AirPlay por URL com
aprovação. Ao enviar a DE/AT ao segundo plano, o sandbox ficou inacessível e
o teste ficou sem o relatório de liberação do player.

No VVD do SDK 0.24.9914, o OS 1.2 instalou e abriu as duas edições. O
diagnóstico e a consulta ao Media Descriptor passaram na geral, e o ensaio
RTSP do áudio AirPlay passou na DE/AT. O player W3C encerrava o aplicativo ao
ler `ERROR_APP_NONE` de um módulo vazio no pacote React Native 4.0.2.

Com a dependência corrigida, no VVD ARM64 do SDK 0.24.12112 as duas edições
reproduziram um MP4 de teste via AirPlay por HTTPS. O ensaio verificou avanço,
pausa, busca, retomada, parada e liberação do player.

O player nativo do 1.2 interpreta a URI `file://` como parte do nome do arquivo
e retorna `Resource not found`. Ao passar o caminho absoluto para a mídia
local, as duas edições reproduziram a amostra do pacote no VVD 1.2. A edição
geral também passou no VVD 2.0 com o pacote de compatibilidade. Nos dois
simuladores, a biblioteca da edição geral reproduziu arquivos de teste nas
listas de gravações e downloads até o fim e liberou o player ao sair.

O player nativo dessa imagem do Vega OS 1.2 recusa URLs HTTP. A Amazon
confirma que a opção para esse tipo de URL chegou no OS 2.0.
[Resposta da equipe Vega](https://community.amazondeveloper.com/t/recommended-media-player-for-http-hls-raw-mpeg-ts-live-streams-and-mkv-on-amazon-vega/29851/10).
A validação em Fire TV física segue pendente.

## Candidatos React Native 0.72 para OS 1.1

Instale os SDKs 0.23.9221 e 2.0.13986 e prepare as dependências de `vega/`
com `npm ci`. Na raiz do repositório, gere os pacotes ARM64 de teste.

```sh
python3 tools/build_vega_deat.py --edition general --os-min 1.1 --target aarch64
python3 tools/build_vega_deat.py --edition deat --os-min 1.1 --target aarch64
```

O build usa o Node 18.20.4 do SDK 0.23.9221 e seu formato de manifesto.
O pacote Kepler 2.1.0 seleciona `IKeplerScript_1`, presente no VVD 1.1.
Com o Kepler 2.2.1, o template pede `IKeplerScript_2` e a instalação nessa
imagem falha. W3C Media 2.1.99 e Media Descriptor 1.1.15 completam o lock
da linha 0.72. O SDK 0.23.9221 gera as ligações nativas a partir dos arquivos
IDL de áudio e mídia copiados localmente do SDK 2.0.13986. Os VPKGs usam
os identificadores das edições geral e DE/AT.

No VVD ARM64 com Vega OS 1.1 (TV Ship/101177590), as duas edições passaram no
diagnóstico de rede, na consulta de codecs e na reprodução local, com pausa,
retomada, liberação ao ir para segundo plano e reabertura pelo controle.
AirPlay por URL HTTPS passou com busca e parada nas duas edições. O módulo
nativo da edição geral reproduziu amostras AAC e ALAC em dois ciclos com
liberação confirmada. O player dessa imagem recusou URLs HTTP. O caminho
direto de reprodução com cabeçalhos HTTP personalizados exige uma API do W3C
Media disponível na linha 0.83.
A cobertura dos demais caminhos de mídia e a validação em Fire TV física
seguem pendentes.

## Ferramentas lado a lado

Os SDKs convivem em `~/vega/sdk`; só um fica ativo globalmente. Neste Mac já
estão instalados 2.0.13986 (ativo), 0.24.12112, 0.24.9914 e 0.23.9221. Para trocar:

```sh
vega sdk use 0.23.9221
vega sdk ls
```

Cada linha pode fixar seu SDK com um `vega-sdk-requirements.json` na própria
pasta. O CLI selecionou os SDKs 0.24.12112 e 0.23.9221 a partir de pastas
separadas, com o SDK global em 2.0.13986.

```json
{"vegaSdkVersion": "0.23.9221"}
```

O Node da linha 0.83 segue `vega/.nvmrc`, que fixa 26.13.0. O candidato 0.72
usa o Node incluído no SDK antigo durante suas etapas de build.

Cada linha compila em seu próprio `build/`. Não trocar o SDK global enquanto
outro build estiver em andamento.

## Em aberto

- **Publicação:** a documentação lida não diz se a loja aceita VPKGs separados
  por versão de OS no mesmo app. A distribuição da linha 0.72 segue pendente.
  Pelo manifesto, `min = "1.2"` e `target = "2.0"` indicam um só pacote para a
  primeira linha.
- **Teste em 1.1:** o VVD do SDK 0.23.9221 iniciou no Mac. Os aparelhos em 1.1
  são elegíveis ao 2.0, então achar um físico nessa versão pode ser difícil.
- **Convivência:** não confirmado se um app 0.72 feito com SDK 0.23 também roda
  em OS 1.2 e 2.0. O SDK 2.0 ainda lista o runtime 0.72, com suporte anunciado
  até 2027 e sem novos recursos.
- **OS 1.0:** procurar um canal oficial de SDK; hoje não há.

## Fontes

- [Versão de OS alvo](https://developer.amazon.com/docs/vega/2.0/target-os-version)
- [Versão de OS no manifesto](https://developer.amazon.com/docs/vega/2.0/manifest-os-version)
- [Compatibilidade entre versões](https://developer.amazon.com/docs/vega/2.0/upgrade-os-version-compatibility)
- [Gerenciar versões do SDK](https://developer.amazon.com/docs/vega/2.0/sdk-manager)
- [Notas do SDK 0.21](https://developer.amazon.com/docs/vega/0.21/vega-release-notes)
- [Notas do SDK 0.24](https://developer.amazon.com/docs/vega/0.24/vega-release-notes)
- [React Native 0.83 no SDK 0.24](https://community.amazondeveloper.com/t/react-native-0-83-available-on-sdk-v0-24/28929)
