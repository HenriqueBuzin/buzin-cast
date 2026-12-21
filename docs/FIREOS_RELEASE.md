# Release coordenado para Fire TV Stick

O objetivo atual é validar a compatibilidade técnica do BuzinCast com os
modelos físicos da família Fire TV Stick, da primeira geração à mais recente.
Neste PC, a matriz cobre os modelos com Fire OS. Os Sticks com Vega OS
seguem na frente do Mac. A consulta de versões e modelos no console e o
teste da licença pela Appstore ficam para a etapa futura de publicação.

`gradle/fireos-release.properties` define a versão e os códigos das três
edições Android, em ambas as fichas. Os dois projetos Gradle leem esse
arquivo. Ao preparar a próxima versão, alterar o plano antes de compilar.

- `legacy.general` / `legacy.nodownload`: API17, códigos 48/49,
  frontend nativo `:fireos-legacy`.
- `compat.general` / `compat.nodownload`: API22, códigos 50/51,
  `:app` com `-PbuzinLegacy=true`.
- `modern.general` / `modern.nodownload`: API25, códigos 52/53, `:app`.

São seis APKs Fire OS. Vega mantém o build separado no Mac/Ubuntu.
A ficha geral usa `com.buzincast.tv`; a ficha sem download/gravação para
Alemanha e Áustria usa `com.buzincast.tv.deat` e sua própria chave pública.
Os sufixos de versão são `-legacy`, `-compat` e, na edição regional,
`-nodownload`. A prévia nativa mantém pacote separado e código 1.

A [Amazon exige códigos distintos e crescentes com a API mínima](https://community.amazondeveloper.com/t/what-does-the-error-message-failed-to-upload-binary-higher-minimum-android-api-level-requires-higher-version-code-mean/2253).
A [seleção dos dispositivos de cada APK é manual](https://developer.amazon.com/docs/app-submission/device-filtering-and-compatibility.html#how-multiple-apk-support-on-amazon-differs-from-google-play).
A numeração não substitui essa seleção. Antes de publicar, conferir também
os códigos que já existem em produção e no Live App Testing em cada ficha;
o plano local não é uma consulta ao console.

Use os mesmos grupos de aparelhos nas duas fichas. A atribuição abaixo é
o plano local e ainda precisa ser conferida no console da Amazon.

- **Nativa (48/49)** — Fire TV Stick de 1ª geração (2014, `AFTM`).
  Atribuir esse modelo à edição nativa mantém o mesmo APK para o firmware
  original Fire OS 3/API17 e para aparelhos atualizados ao Fire OS 5/API22.
  A atualização do primeiro Stick passou diretamente do Fire OS 3 para
  o 5. [Histórico da atualização](https://www.golem.de/news/amazon-umfangreiches-update-fuer-fire-tv-und-fire-tv-stick-geplant-1508-115828.html).
- **Compatível (50/51)** — Fire TV Stick de 2ª geração e Basic Edition
  (`AFTT`), Fire OS 5/API22. Selecionar ambos se aparecerem separadamente.
- **Moderna (52/53)** — Stick 4K de 1ª geração (`AFTMM`), Fire OS 6/API25.
  No Fire OS 7/API28, selecionar Stick de 3ª geração (`AFTSSS`), Stick Lite
  e Stick HD de 2024 (`AFTSS`) e Stick 4K Max de 1ª geração (`AFTKA`).
  No Fire OS 8/API30, selecionar Stick 4K de 2ª geração (`AFTKM`), Stick
  4K Max de 2ª geração (`AFTKRT`) e Stick 4K Plus (`AFTMA08C15`).

Conferir o nome comercial de cada opção. A Amazon lista soundbars com o
mesmo código `AFTMM` do Stick 4K de 2018. Manter a seleção limitada a Sticks
e reservar o 4K Select de 2025, o HD de 2026 e o 4K de 3ª geração de 2026
para a faixa Vega. O catálogo oficial consultado em 19/11/2026 lista Fire
OS 14 e 16 como famílias do sistema, mas nenhum Stick Fire OS nessas famílias.
[Catálogo de dispositivos](https://developer.amazon.com/docs/device-specs/identify-fire-tv-devices.html) ·
[Famílias Fire OS](https://developer.amazon.com/docs/fire-tv/fire-os-overview.html).

## Conferência repetível

No Windows, o script abaixo gera os releases compatível e moderno com a
numeração do plano. Use `-Target compat` para API22 e `-Target modern`
para API25. Acrescente `-RegionalAppstoreAssets` para a ficha DE/AT.

```powershell
./tools/Build-FireOs.ps1 -Target compat -Release -PosixBin /caminho/msys64/usr/bin
./tools/Build-FireOs.ps1 -Target modern -Release -PosixBin /caminho/msys64/usr/bin -RegionalAppstoreAssets /caminho/local/chave-de-at
```

Os arquivos ficam em `outputs/fireos/coordinated`, com o nome da edição
(`compat.general.apk`, por exemplo). Para a edição nativa, use
`-Target legacy -Release` com o nome e código explícitos definidos no plano.

O comando abaixo gera manifestos de release reais nas seis configurações,
copia cada resultado imediatamente e confere o conjunto. Não compila APKs,
não instala apps e não altera a loja. O diretório regional contém somente
a chave pública da ficha DE/AT; não deve ser adicionado ao Git.

```powershell
./tools/Check-FireOsRelease.ps1 -RegionalAppstoreAssets /caminho/local/chave-de-at -Python python
```

Saída padrão: `outputs/fireos-release-manifests/report.json`. O parâmetro
`-Editions` permite um subconjunto, por exemplo `legacy.general,compat.general`.
Somente uma execução com as seis edições exige o conjunto completo.

O verificador também aceita os APKs finais, sem depender dos nomes dos arquivos:

```powershell
python tools/check_fireos_release.py --apk legacy.general=outputs/fireos/legacy-store/fireos-legacy-release.apk --apk legacy.nodownload=outputs/fireos/legacy-store-nodownload/fireos-legacy-release.apk --aapt /caminho/android-sdk/build-tools/aapt
```

Repetir `--apk EDICAO=CAMINHO` para cada arquivo e acrescentar `--require-all`
para exigir os seis. `--manifest` aceita XML gerado pelo Gradle. Não repetir
uma edição na mesma chamada. `--output` salva o JSON; erros encerram com
status 1. Sem artefatos, a chamada só verifica o plano e informa
`completeSet=false`.

A conferência padrão cobre pacote, API mínima, ausência de filtro de API
máxima, versão e ausência de depuração. O JSON lista as arquiteturas com
a biblioteca nativa do receptor em cada APK. A matriz completa exige
ARMv7 nos APKs nativos e ARMv7 e ARM64 nos compatíveis e modernos.
Para verificar as assinaturas, passe também `--apksigner-jar` com o caminho
de `lib/apksigner.jar` do
Android SDK Build Tools. A conferência valida a assinatura a partir da API
mínima de cada APK e exige o mesmo certificado nos arquivos da mesma
ficha. O JSON registra `signaturesVerified` e a impressão digital do
certificado de cada APK. Os testes de execução, a licença Amazon, as
restrições regionais e a revisão da seleção de aparelhos permanecem etapas
separadas.

Para conferir se os testes de abertura usaram os APKs entregues, acrescente
`--smoke EDICAO=RELATORIO_JSON` para cada execução. O verificador compara a
soma SHA-256, o pacote, o certificado, a API do emulador e o resultado do
RTSP e da chave da ficha. Com `--require-smoke`, exige cobertura das duas
fichas nas APIs 17 e 22 para os APKs nativos, 22 para os compatíveis e 25,
28 e 30 para os modernos. É possível incluir mais de uma execução por API
quando muda a ABI do emulador, a ABI forçada na instalação ou a ponte de
tradução. O campo `emulatorExecutions` registra essas diferenças. Testes
físicos e da licença Amazon seguem separados.

A rodada local 0.6.7 com códigos 48 a 53 passou nas doze execuções.
O relatório `outputs/fireos/coordinated/current-fireos-matrix/verified-emulator-matrix.json`
vincula os resultados aos seis APKs assinados e registra as bibliotecas
nativas de cada arquitetura. As duas edições abriram, responderam por
RTSP e reproduziram um MP4 via AirPlay. O menu manteve a seleção, e os
controles de gravação ficaram ocultos na edição DE/AT. A API 17 foi
testada em ARMv7, e as APIs 22, 25, 28 e 30 em x86_64. Os testes físicos
anteriores no AFTMM usaram APKs com outros SHA-256.

## APKs atualizados em 11 de dezembro de 2026

Os APKs compatíveis e modernos 50 a 53 foram recompilados e assinados com
os fontes do commit `2a4bfdf`. Os APKs nativos 48 e 49 foram reutilizados
com os mesmos SHA-256 porque seus fontes de produção permaneceram iguais.
Todas as bibliotecas nativas incluídas nos APKs recompilados são idênticas
às da rodada anterior.

Os quatro APKs recompilados passaram nas duas edições em suas respectivas
APIs 22, 25, 28 e 30 no emulador x86_64. Os testes confirmaram abertura,
RTSP, navegação, reprodução AirPlay por URL e parada. O relatório
`outputs/fireos/coordinated/release-after-download-testability/verified-matrix.json`
vincula 22 execuções aprovadas aos seis APKs assinados, incluindo os
testes legados cujos SHA-256 permaneceram iguais.

Os dois APKs compatíveis também passaram no Android 5.1 ARMv7 com 1 GiB
e sem ponte de tradução. A edição geral passou no perfil limpo após um
diálogo de erro do sistema interromper a primeira rodada. O comando de
reprodução respondeu em 10,34 s no teste aprovado. Os dois APKs modernos
passaram na API 30 com `armeabi-v7a` e `arm64-v8a` pela ponte
`libndk_translation.so`. A validação no Stick físico de 2014 está pendente.

Os três APKs DE/AT desta rodada, códigos 49, 51 e 53, passaram também em
um Fire TV Stick 4K de 1ª geração (`AFTMM`, Fire OS 6, ARMv7). Cada APK
abriu pelo componente de TV, respondeu por RTSP, buscou um MP4 pela rede
local, avançou a reprodução e parou por comando. Os APKs de teste foram
removidos ao final. O relatório `aftmm-physical.json`, no mesmo diretório
da matriz, vincula cada execução ao SHA-256 do APK.

No mesmo Fire OS 6 físico, o APK legado DE/AT (49) recebeu quadros H.264
vermelho e azul por retransmissão. Na troca para AirPlay, a conexão anterior
fechou e o aparelho exibiu o quadro verde do MP4 servido pela rede local.
O teste confirmou o avanço e a parada do vídeo e removeu o APK ao final.
O relatório fica em `aftmm-legacy-relay/report.json` no diretório da matriz.

O APK moderno geral (52) também passou no Fire OS 6 físico. A instalação
existente, código 42, foi atualizada via `adb install -r` com o mesmo
certificado. A leitura do APK no aparelho confirmou o SHA-256 do candidato.
O app abriu, respondeu a RTSP, reproduziu um vídeo pela rede e parou por
comando. O download salvou um MP4 H.264 de 48 segundos. A decodificação no
computador confirmou que seus quadros reproduziam a amostra original. O
arquivo de teste foi removido e o APK geral 0.6.7 ficou instalado. O relatório
`aftmm-general-physical.json` registra esses resultados.

No Android 4.2 ARMv7, os dois APKs legados assinados também passaram pela
interface de download. A edição geral converteu um WebM de 25 segundos
para MP4 com H.264 e AAC. O FFmpeg decodificou o arquivo exportado sem
erros. A edição DE/AT reproduziu a amostra de 40 segundos com o controle de
download oculto. Os relatórios ficam em `api17-armv7-download-export` e
`api17-armv7-download-paused` no diretório da matriz. O teste confirma o
avanço da reprodução antes de pausar para ler os controles e aceita
`--download-timeout` para conversões mais lentas no emulador.

No Android 4.2 x86, `tools/test_legacy_network.py` exercitou a troca de
endereço IP e a perda de rede com os APKs legados assinados. Na recuperação,
o teste conferiu RTSP, anúncios mDNS no novo endereço, identidade do receptor
e o estado da opção de reconexão automática. O APK auxiliar de descoberta
conferiu também os indicadores de reprodução por URL que a edição assinada
anuncia. Os relatórios ficam em `api17-x86-network-reconnect` no diretório
da matriz. No Android 4.2 ARMv7, a sessão RTSP permaneceu aberta com a rede
estável. A troca de IP interrompeu o ADB do emulador antes da conferência
da reconexão nessa arquitetura.

## Execução do APK nativo no Android 5.1

As duas edições nativas assinadas, 48 e 49, passaram no emulador API22.
O teste verificou abertura, RTSP, navegação, tela Sobre, chave pública da
ficha e assinatura v1. Assim, a mesma edição tem evidência de execução
nas APIs 17 e 22. O AFTM físico e a licença da loja ainda exigem validação.

Para repetir no emulador API22, adicione `--device-sdk 22` à chamada de
`tools/test_legacy_store.py` para o APK nativo. O script aceita tanto o
serial `emulator-5554` do ADB quanto o endereço TCP local
`127.0.0.1:5555`. Em ambos os casos, ele verifica o sistema convidado
antes de instalar. Os relatórios locais do
ensaio estão em `outputs/fireos/coordinated/legacy.general-api22-early`
e `outputs/fireos/coordinated/legacy.nodownload-api22-early`.

## Execução dos APKs compatíveis no Android 5.1

Os APKs 50 e 51 passaram na API22 x86-64, com abertura pelo atalho da TV,
resposta RTSP, menu, tela Sobre e chave pública da ficha. As capturas de
Ferramentas mostram o botão de gravação na edição geral e a seção sem
gravação na edição DE/AT. Isso verifica a interface de gravação nesse
ensaio. O teste de abertura não exercita um download nem uma gravação real.

O relatório local `outputs/fireos/coordinated/signed-48-51.json` confirma
pacote, versão, API mínima e certificado para os quatro APKs disponíveis
neste ensaio. Os relatórios de abertura estão nas pastas
`compat.general-density160` e `compat.nodownload-smoke` no mesmo diretório.
Esses primeiros APKs foram gerados com as mudanças compartilhadas de UxPlay
até o patch 0019. A rodada com o patch 0020 está registrada abaixo.

Nos candidatos reconstruídos após a recuperação da fila de retransmissão
legada, os APKs compatíveis 50 e 51 abriram no Android 5.1 x86_64, preservaram
a seleção no menu e mostraram a interface de Ferramentas da edição correta.
Ambos buscaram o MP4 de teste via AirPlay por URL, avançaram a posição e
pararam por comando. Os relatórios vinculam essas execuções aos SHA-256 em
`outputs/fireos/coordinated/refresh-0755208/compat.*-api22/report.json`.

## Execução do APK moderno geral

O APK 52 passou nos emuladores API25, API28 e API30, cobrindo as bases
Android dos Fire OS 6, 7 e 8. Os três relatórios registram a mesma soma
SHA-256, a assinatura, a chave pública da ficha, a abertura pelo atalho,
o RTSP, o menu e a tela Sobre. Em `outputs/fireos/coordinated`, os
relatórios ficam em `modern.general-api25`, `modern.general-api28-retest`
e `modern.general-api30-retest`. Na API28, o primeiro teste capturou um
erro do app de mensagens do emulador. Na API30, o redirecionamento fechou
a conexão antes de o receptor responder. A repetição passou com o log
filtrado pelo processo do BuzinCast e a espera pela primeira resposta RTSP.

A imagem API30 também executou o mesmo APK com `--abi armeabi-v7a` e
`--abi arm64-v8a`. O teste confirma a ABI instalada no gerenciador de
pacotes antes de abrir o app. As duas execuções passaram com RTSP pela
ponte `libndk_translation.so`. Os relatórios são
`modern.general-api30-armeabi-v7a` e `modern.general-api30-arm64-v8a`.
Esse teste exercita as bibliotecas ARM por tradução em um emulador x86-64.

## Matriz inicial dos seis APKs assinados

O APK regional 53 passou nas APIs 25, 28 e 30 com o mesmo SHA-256 nas três
execuções. `outputs/fireos/coordinated/verified-emulator-matrix.json`
confirma os seis APKs 48–53, seus certificados e os doze testes de abertura
X86 vinculados aos respectivos arquivos.

Na API25, os APKs assinados 52 e 53 também passaram na checagem da tela
Ferramentas. A ação Preparar gravação aparece na edição geral e os controles
de gravação e download não aparecem na área verificada na edição DE/AT.
Os relatórios ficam em `outputs/fireos/coordinated/edition-tools-api25`.
Essa verificação cobre a interface. A execução de gravação e download
permanece uma etapa separada.

A matriz registra os APKs nativos originais. Em um teste adicional, os
APKs 48 e 49 caíram ao carregar a biblioteca ARMv7 pelo tradutor
`libndk_translation.so` da API30. O APK 50 passou nas mesmas condições.
Uma cópia de diagnóstico com a biblioteca ARM extraída do 48 também
caiu no carregamento. Isolar apenas a detecção de CPU do OpenSSL permitiu
carregar a biblioteca e executar o parser.

## Recompilação ARMv7 dos APKs legados

Os dois APKs foram recompilados, passaram no lint de release e mantiveram
a assinatura de produção, a API mínima 17 e os códigos 48 e 49. A
biblioteca ARMv7 deixou de executar a sondagem de CPU ao carregar. A
biblioteca x86 empacotada é idêntica à dos APKs originais.

- Geral: `f38cd0320b8f63580106abbfa1cd60945800d6924ae5b4e73eb38f55073bbcdb`.
- DE/AT: `1ef64515613b989065aa34a3606691b09ea4cd6619e6d20b02ace365edd9093f`.

Os dois passaram na API30 com `armeabi-v7a` e `libndk_translation.so`,
incluindo abertura, resposta RTSP e a interface da edição correspondente.
Os APKs e os relatórios `corrected-signed.json`,
`general-api30-armv7/report.json` e `nodownload-api30-armv7/report.json`
ficam em `outputs/fireos/coordinated/legacy-arm-noasm`.

Os quatro testes dos APKs corrigidos em x86, nas APIs 17 e 22, também
passaram. `outputs/fireos/coordinated/verified-corrected-emulator-matrix.json`
vincula os seis APKs assinados e os doze testes de abertura aos respectivos
hashes. Essa matriz precede o patch compartilhado UxPlay 0020.

A validação em um Fire TV Stick antigo e a licença pela Appstore
continuam pendentes.

## APKs legados com UxPlay 0020

Os APKs legados da revisão `4bb3a05` passaram no build e no lint de
release. Mantêm a assinatura de produção, a API mínima 17 e os códigos 48
e 49. Os SHA-256 são:

- Geral: `2e97c1e7b236d325fa1aa8082bdecbe66dd1e14bd48a55bfd90f514c8c810791`.
- DE/AT: `f5fb8f5481d2c754330bddb35de0314324fb102383cc883bd71145e90ae457fc`.

Os dois abriram e responderam ao RTSP na API17 x86 e na API30 com ARMv7
via `libndk_translation.so`. A ação de gravação apareceu em Ferramentas
na edição geral e ficou oculta na DE/AT. Os APKs, o relatório de assinatura
`legacy-signed.json` e os relatórios de execução `legacy.*-api17/report.json`
e `legacy.*-api30-armv7-clean/report.json` ficam em
`outputs/fireos/coordinated/refresh-4bb3a05`.

Uma execução adicional com Android 4.2 ARMv7 no emulador clássico
(SDK Tools 25.2.5) carregou via `dlopen` a biblioteca `libfireos3_probe.so`
extraída dos APKs assinados. O arquivo é idêntico nas duas edições, com
SHA-256 `6cba0573843b141687f65ec43a0c50e8be146e459051be23e979d540473fae8c`.
O resultado `api17-native-loader-result.txt` confirma as dependências e
os inicializadores nativos nessa combinação. O executável de teste usou
essa mesma biblioteca para iniciar o receptor e confirmou `RTSP/1.0 200`
em loopback, registrado em `api17-native-receiver-result.txt`. Nas primeiras
tentativas de instalação, o watchdog reiniciou o gerenciador de pacotes
e outra tentativa excedeu o prazo do ADB. Com a imagem de dados já
inicializada, o boot sem animação e prazo de ADB ampliado, os dois APKs
legados completos instalaram e passaram na API17 ARMv7. Os relatórios
`legacy.*-api17-armv7-warm/report.json` registram abertura, RTSP,
navegação, tela Sobre, assinatura e chave pública de cada ficha. Os dois
pacotes foram desinstalados ao final.

Os seis APKs reconstruídos passaram no build, no lint de release e na
verificação de pacote, API mínima, versão e assinatura em `signed-matrix.json`
no mesmo diretório. Esse relatório verifica os seis artefatos exportados.
O relatório `verified-refreshed-matrix.json` vincula os mesmos seis APKs
a 12 testes aprovados de abertura e RTSP nas APIs 17, 22, 25, 28 e 30.
O teste no Fire TV Stick de 1ª geração, a licença pela Appstore e a atribuição
de modelos na loja continuam pendentes.

O APK moderno DE/AT (código 53) também foi instalado via ADB em um Fire TV
Stick 4K de 1ª geração (`AFTMM`, Fire OS 6/API25). Com as duas edições
ativas, a edição regional mostrou erro ao iniciar o receptor. A porta
7000 só ficou livre ao parar a edição geral. Com a edição geral parada,
a DE/AT abriu em primeiro plano e respondeu `RTSP/1.0 200`. Ao final, o
APK de teste foi removido e a edição geral foi reaberta. O relatório
`modern.nodownload-aftmm-isolated.json` registra o teste local. A licença
pela loja segue pendente.

No mesmo Fire OS 6 físico, os APKs DE/AT legado (49) e moderno (53) foram
instalados e testados separadamente em `armeabi-v7a`. Ambos mostraram
**Pronto para conectar** e responderam `RTSP/1.0 200`. Os relatórios
`*.nodownload-aftmm-confirmed.json` e as capturas `*-aftmm-confirmed-home.png`
ficam junto da matriz. Os dois APKs de teste foram removidos e a edição
geral instalada anteriormente foi reaberta. O APK legado ainda precisa ser
testado no Stick de 2014 (`AFTM`).

Os três APKs DE/AT (49, 51 e 53) também reproduziram um MP4 de teste via
AirPlay por URL no Fire OS 6 físico. Em cada edição, o receptor buscou o
vídeo pela rede local e reportou avanço da posição antes do comando de
parada. Os relatórios `*.nodownload-aftmm-lan-playback-retry.json` vinculam
os testes aos SHA-256 dos candidatos assinados. Os APKs de teste foram
removidos e a edição geral foi reaberta.

Os dois APKs legados assinados (48 e 49) também reproduziram o mesmo MP4
no Android 4.2 x86. O teste passou pela entrada AirPlay por URL,
requisição HTTP do vídeo, avanço da reprodução e comando de parada.
Os relatórios `legacy.*-api17-playback.json` registram a API, a ABI e o
SHA-256 de cada APK. Os pacotes foram desinstalados ao final.

Os mesmos APKs também passaram nesse teste no Android 4.2 ARMv7, sem
ponte de tradução. Os relatórios `legacy.*-api17-armv7-playback-verified.json`
confirmam o SHA-256, a abertura e o avanço da reprodução nas duas edições.
Os pacotes foram desinstalados após o teste.

### Exportação no Android 4.2

O APK de teste com a seleção de formato suportado pelo decodificador
(`a6da35d`) passou nos 89 testes unitários de `:fireos3-runtime` e na
exportação em Android 4.2 x86. A instrumentação cobriu MP4, HLS, DASH,
reprodução local, cancelamento e reinício da conversão. O FFmpeg e o
FFprobe 9.0.2 conferiram os 15 arquivos exportados. O relatório
`outputs/fireos/coordinated/legacy-decoder-colors/api17-download-ffmpeg902/report.json`
registra os SHA-256 dos APKs de teste e a desinstalação ao final.

Para reproduzir a comparação de AAC com múltiplos períodos DASH, passe
`--ffmpeg` e `--ffprobe` da versão 9.0.2 para `tools/test_legacy_gestures.py`.
A versão 9.1 mediu 789 amostras a menos tanto na exportação atual quanto
na amostra de referência anterior. Com 9.0.2, as duas tiveram a mesma
medição de início, duração e nível de áudio no fim.

A repetição com a cópia otimizada de vídeo YUV420 (`5afdc19`) concluiu as
15 exportações no Android 4.2 x86. O relatório está em
`outputs/fireos/coordinated/legacy-download-armv7-yuv/general-api17-x86-retry/report.json`.
No Android 4.2 ARMv7, o teste isolado exportou o WebM e o FFmpeg verificou
os quadros e o áudio (`verified-webm-export.json`, no mesmo diretório).
A suíte completa em ARMv7 encerrou com SIGSEGV no Dalvik ao chegar ao WebM,
logo após o registro de reinício do cache JIT. O relatório está em
`general-api17-armv7/report.json`. Com o interpretador do Dalvik, a mesma
suíte retornou `Media loading timed out` no WebM, sem queda do processo
(`general-api17-armv7-interpreter/report.json`). A causa e o comportamento
do APK no Fire TV Stick de primeira geração ainda precisam de validação.

Uma execução posterior com o interpretador completou os nove primeiros
arquivos, incluindo o WebM. O FFmpeg decodificou os nove e confirmou o
alinhamento do AAC no WebM e no AVC/Vorbis. O teste interrompeu o caso
AVC/Vorbis de 96 kHz ao atingir seu prazo de 90 segundos. O relatório está em
`outputs/fireos/coordinated/legacy-download-stall-details/general-api17-armv7-interpreter/report.json`.
As verificações independentes estão em `verified-recovered-exports.json`
no mesmo diretório.
Para repetir a suíte em emuladores ARM mais lentos, use
`--download --download-case-timeout 240 --adb-timeout 3900` em
`tools/test_legacy_gestures.py`. A opção amplia o prazo do teste, registra
o progresso de cada exportação e preserva o prazo de inatividade do app.

Uma repetição com esse prazo mostrou outra falha no WebM. A calibração AAC
levou cerca de 55 segundos, e o limite de inatividade disparou logo depois
que o codec ficou pronto, antes da primeira amostra de saída. O reparo
reinicia a contagem depois de inicializar o transcodificador. O limite de
45 segundos continua valendo quando a inicialização terminou e a exportação
fica sem produzir amostras. O log está em
`outputs/fireos/coordinated/legacy-download-arm-extended/arm-download-timeline.log`.
Com a correção, a suíte Android 4.2 x86 validou 15 arquivos com FFmpeg 9.0.2,
além da falha de origem, do cancelamento e do reinício da exportação.
O relatório está em
`outputs/fireos/coordinated/legacy-download-codec-init/general-api17-x86/report.json`.

No Android 4.2 ARMv7, a execução com o interpretador rápido concluiu os 15
arquivos, incluindo o AVC/Vorbis de 96 kHz e o áudio 5.1. O FFmpeg verificou
os 15 arquivos recuperados, comparou os quadros e conferiu a sincronização
do AAC. A verificação posterior ao cancelamento atingiu o prazo de 30 segundos para
uma nova conversão WebM. O teste de reinício agora usa o mesmo prazo de
exportação configurado para os outros arquivos. O relatório da rodada está
em `outputs/fireos/coordinated/legacy-download-codec-init/general-api17-armv7-fast/report.json`.
As verificações dos arquivos estão em `verified-recovered-exports.json`
no mesmo diretório.

A repetição no Android 4.2 ARMv7 com o prazo corrigido passou do início ao
fim. O FFmpeg 9.0.2 conferiu os 15 arquivos. A instrumentação verificou
reprodução local, biblioteca, falha de origem, cancelamento, liberação dos
codecs e reinício da conversão. O relatório da repetição está em
`outputs/fireos/coordinated/legacy-relay-constructor/general-api17-armv7-fast/report.json`.

Com os dois APKs recompilados em `outputs/fireos/coordinated/refresh-yuv-5afdc19`,
o teste pela interface no Android 4.2 x86 converteu um WebM de 40 segundos
em MP4 na edição geral e confirmou que o controle de download fica oculto
durante a reprodução no DE/AT. Os relatórios são `*-webm-api17-x86-longer/report.json`.
Use `--download-smoke --url-fixture /caminho/amostra.webm` em `tools/test_legacy_store.py`
com um WebM de cerca de 40 segundos. Os mesmos APKs passaram na retomada
do relay e na troca para AirPlay nos emuladores Android 4.2 ARMv7 e Android
5.1. O relatório `verified-legacy-signed-api17-armv7-api22.json` vincula
esses testes aos SHA-256 e às assinaturas dos dois APKs.

A rodada assinada posterior, com a correção do prazo de inatividade e a
compatibilidade do construtor Java do relay, fica em
`outputs/fireos/coordinated/legacy-relay-constructor/signed`. O relatório
`verified-local-candidates.json` confere a assinatura e vincula os APKs aos
testes Android 4.2 x86 de exportação geral e restrição DE/AT.
`verified-armv7-candidates.json` vincula os mesmos APKs aos testes Android
4.2 ARMv7 de retomada da retransmissão e troca para AirPlay. O emulador
executou a ABI `armeabi-v7a` sem ponte de tradução.

Os candidatos posteriores, com a correção de encerramento do Cast,
estão em `outputs/fireos/coordinated/legacy-cast-shutdown/signed`.
`verified-x86-candidates.json` registra a exportação na edição geral e a
restrição DE/AT no Android 4.2. `verified-legacy-api17-armv7-api22.json`
vincula os mesmos APKs aos testes de retransmissão e AirPlay no Android
4.2 ARMv7 e no Android 5.1.

Os APKs legados assinados também foram reconstruídos com essa correção.
`legacy.general.apk` (48) e `legacy.nodownload.apk` (49) abriram e
responderam a RTSP no Android 4.2 ARMv7 e no Android 5.1 x86_64.
Nos quatro testes passaram a navegação, o menu lateral com seleção
persistente e a tela Sobre. A ferramenta de gravação apareceu na edição
geral e ficou oculta no DE/AT. Os pacotes foram desinstalados ao final.
`outputs/fireos/coordinated/legacy-decoder-colors/legacy-verified-api17-api22.json`
vincula os quatro testes aos SHA-256 e às assinaturas dos dois APKs.
O teste no Stick físico de 2014 (`AFTM`) continua pendente.

Os APKs nativos com a correção que mantém a conexão Cast durante uma
atualização de status atrasada ficam em
`outputs/fireos/coordinated/cast-slow-ui-signed-matrix`. No Android 4.2
x86, as duas edições assinadas passaram no teste de troca da retransmissão
para AirPlay. A edição geral converteu e salvou um WebM como MP4. A edição
DE/AT reproduziu o mesmo WebM com o controle de download oculto.
Os relatórios `legacy.*-download-api17-x86/report.json` vinculam os
resultados aos SHA-256 dos APKs.

O relatório `verified-emulator-matrix.json`, nesse mesmo diretório,
vincula os seis APKs com essa correção a doze testes aprovados. As duas
edições nativas passaram na API 17 ARMv7 com GPU habilitada, incluindo
abertura, RTSP, progressão do vídeo e troca da retransmissão para AirPlay.
As APIs 22, 25, 28 e 30 foram testadas em x86_64. O primeiro Stick físico
continua pendente.

Na API 22, um emulador ARMv7 com 1 GiB de RAM executou os APKs legados e
compatíveis com a ABI `armeabi-v7a` instalada e sem ponte de tradução.
As duas edições legadas e a compatível DE/AT passaram em abertura, RTSP,
navegação, reprodução AirPlay por URL e parada. Na primeira execução, a
edição compatível geral abriu e aceitou a conexão RTSP. O teste de
reprodução atingiu seu prazo de 10 segundos aguardando a resposta a
`POST /play`. O receptor pode esperar até 10 segundos dentro da própria
requisição pela preparação do player. O teste passou a dar 15 segundos
por padrão e a medir o tempo da resposta. Os relatórios da primeira
execução ficam em `outputs/fireos/coordinated/fireos5-native-armv7`.
A primeira repetição da edição compatível geral parou na navegação,
quando o Android mostrou o aviso de que o processo do sistema não
respondia. O relatório e a hierarquia de UI ficam em
`outputs/fireos/coordinated/fireos5-native-armv7-compat-retest/compat.general`.
Em um perfil limpo do mesmo emulador ARMv7 com 1 GiB, o mesmo APK geral
passou em abertura, RTSP, navegação, reprodução e parada. Nessa execução,
`POST /play` respondeu em 3,56 segundos. O relatório está em
`outputs/fireos/coordinated/fireos5-native-armv7-compat-clean/compat.general/report.json`.

No Android 11 x86_64, as duas edições modernas também passaram com
`armeabi-v7a` e `arm64-v8a` selecionadas na instalação. A ponte
`libndk_translation.so` executou as bibliotecas ARM. As quatro execuções
confirmaram abertura, RTSP, reprodução AirPlay por URL e parada. Os
relatórios vinculam a ABI instalada e o SHA-256 de cada APK em
`outputs/fireos/coordinated/fireos8-translated-arm-clean`.
O arquivo `verified-api-and-abi-matrix.json`, no mesmo diretório, consolida
22 execuções aprovadas por API e arquitetura com os SHA-256 dos seis APKs
assinados, incluindo as quatro execuções aprovadas em ARMv7 na API 22.

O teste instrumentado do Cast também passou na API 17 em ARMv7 e x86 com a
mesma prévia de depuração. Ele verificou a resposta após uma pausa de 6,5 s
da interface e o encerramento de uma conexão TLS incompleta ao desativar o
Cast, antes do prazo normal do handshake. Um cliente externo confirmou
TLS 1.2 e a resposta ao heartbeat. Os relatórios, com os SHA-256 da
prévia e da instrumentação, ficam em
`outputs/fireos/coordinated/legacy-cast-shutdown-deadline`.

Para testar também a reprodução AirPlay por URL no APK assinado, acrescente
`--url-fixture fireos3-probe/src/main/assets/url_formats/sample.mp4` ao comando
de `tools/test_legacy_store.py`. O script serve o MP4 localmente, confirma a
requisição de mídia e o avanço da reprodução, envia `/stop` e confirma que
o receptor deixa de reportar o player como pronto. O relatório registra
esses resultados em `airplay_url` junto ao SHA-256 do APK.

As duas edições assinadas passaram nesse teste no Android 4.2 ARMv7 e no
Android 5.1 x86_64. Cada execução buscou o MP4 de oito segundos, avançou
mais de um segundo, encerrou a reprodução por comando e desinstalou o app.
Os quatro relatórios `legacy.*-api17-armv7-url-retry/report.json` e
`legacy.*-api22-url/report.json` ficam no mesmo diretório dos APKs. Na
edição geral em ARMv7, o Android relatou timeout de abertura. O teste
confirmou a atividade retomada antes de verificar o receptor e a reprodução.

### Gravação de espelhamento

Em Android 4.2 x86, a prévia geral passou na captura de H.264 e ALAC por
callbacks sintéticos, gravação em MKV com PCM, abertura pelo link de
exportação, reprodução local e exclusão do arquivo. A prévia DE/AT passou
nos testes que verificam a ausência dos controles e o bloqueio interno de
gravação e download. Os relatórios ficam em `api17-x86-recording-paced`,
`api17-regional-recording` e `api17-regional-download`, no diretório
`outputs/fireos/coordinated/legacy-decoder-colors`.

No Android 4.2 ARMv7, o mesmo fluxo passou no emulador clássico com `-gpu on`
e `ro.kernel.qemu.gles=1`. O app gravou, reproduziu e excluiu o MKV. O FFmpeg
decodificou as duas faixas, com 60 quadros H.264 e 193 pacotes de áudio PCM
estéreo de 44,1 kHz. O relatório `api17-armv7-recording-gpu-paced/report.json`
registra os SHA-256 dos APKs de teste e a desinstalação ao final.

Na execução anterior com `-gpu off`, o Android registrou que a `TextureView`
precisava de aceleração gráfica. O player avançou até o fim do arquivo sem
reportar dimensões de vídeo. Para repetir o teste de gravação no emulador
clássico, habilite a GPU e use `--adb-timeout 600` com
`tools/test_legacy_gestures.py`. A entrada sintética mantém os timestamps
do vídeo e espaça o envio dos quadros para o decodificador acompanhar na
emulação ARM. A validação física no Stick de 2014 segue pendente.

### DLNA e FCast no Android 4.2

As prévias geral e DE/AT passaram no FCast v2 no emulador ARMv7 com GPU.
Os testes verificaram descoberta DNS-SD, negociação TCP, reprodução por
HTTP, controles e encerramento da sessão. Os relatórios ficam em
`api17-armv7-general-fcast` e `api17-armv7-nodownload-fcast`.

As duas edições também passaram em DLNA no ARMv7. O cenário cobre descoberta
SSDP, comandos SOAP, reprodução, busca, legenda e exibição de fotos. Os
relatórios ficam em `api17-armv7-general-dlna-buffer` e
`api17-armv7-nodownload-dlna-photo`. A primeira execução DE/AT falhou na
etapa da legenda. O teste passou a usar um vídeo de oito segundos e um
servidor de mídia com suporte a requisições HTTP por intervalo.

O cenário mais recente controla a retenção da resposta HTTP durante a
recarga da legenda, para verificar o buffering antes de liberar o vídeo.
As duas edições passaram nessa configuração no x86, assim como a geral no
ARMv7. Na execução DE/AT em ARMv7, a legenda passou e o Android registrou a
abertura da atividade de foto, mas a atividade excedeu o prazo de espera
do teste. A repetição com prazo ampliado passou, incluindo a conferência
da foto e dos controles. Os relatórios `api17-*-dlna-buffer`, como os relatórios
anteriores, ficam em
`outputs/fireos/coordinated/legacy-decoder-colors`.

### Controles e retransmissão entre TVs

O toque e o controle direcional passaram durante a parada e o reinício do
receptor em Android 4.2 ARMv7. O relatório é
`api17-armv7-general-gestures/report.json`.

O build nativo da API17 deriva as chaves de pareamento da retransmissão
com OpenSSL. O código mantém o mesmo protocolo BZCAST02 e os parâmetros
PBKDF2-HMAC-SHA1, 100.000 iterações e 256 bits. O teste compara o resultado
a um vetor independente e exercita envio e recepção com um cliente Python.
No x86, passaram tanto a interoperabilidade quanto o cenário completo com
interface, vídeo, áudio e alternância de saída. Os relatórios são
`api17-x86-general-relay-native-kdf` e `api17-x86-general-relay-app-native-kdf`.

Antes da mudança, os testes ARMv7 atingiram o timeout durante a confirmação
da conexão. Com a derivação nativa, a edição geral conectou, reproduziu AVC
e PCM e passou na medição do relógio durante a transmissão. O teste chegou
à troca da retransmissão para a reprodução por URL, etapa que falhou
naquela execução. O relatório é `api17-armv7-general-relay-app-clock`.
No DE/AT, o mesmo cenário passou pelo vídeo e pelo áudio e avançou até a
reconexão com o receptor AirPlay parado. A confirmação dessa reconexão
excedeu o prazo. O relatório é `api17-armv7-nodownload-relay-app-clock`.

Os APKs legados assinados com a alteração são `legacy.general-native-kdf.apk`
e `legacy.nodownload-native-kdf.apk`. As duas edições passaram na verificação
de assinatura, abertura, navegação e reprodução AirPlay por URL no Android
5.1. `legacy-native-kdf-signed.json` registra os SHA-256 dos APKs. Os arquivos
e relatórios ficam em `outputs/fireos/coordinated/legacy-decoder-colors`.

Na edição geral em ARMv7, o cliente independente no PC confirmou o
pareamento e a troca de pacotes de vídeo e áudio nas duas direções. O
relatório é `api17-armv7-general-relay-independent/report.json`. O DE/AT
avançou além da etapa de recepção, mas uma conexão posterior do mesmo
cenário excedeu o prazo de confirmação. A execução ficou registrada em
`api17-armv7-nodownload-relay-independent/report.json`.

O teste da troca para reprodução por URL passou a usar um clipe de oito
segundos e exige avanço de reprodução com o vídeo a 160×90. O cenário passou
no Android 4.2 x86 em `api17-x86-general-relay-app-handoff`. Na repetição em
ARMv7, a conexão entre os dois papéis no mesmo emulador atingiu o timeout antes
de chegar à troca. O relatório é `api17-armv7-general-relay-app-handoff`.

O teste `tools/test_legacy_store.py` cobre a mesma transição no APK assinado
com o cliente da retransmissão no PC. Use `--relay-fixture` com um quadro
IDR AVC Annex B vermelho de 160×90 e `--url-fixture` com um MP4 verde.

```powershell
ffmpeg -f lavfi -i "color=c=red:s=160x90:r=15" -frames:v 1 -pix_fmt yuv420p -c:v libx264 -profile:v baseline -f h264 relay-red.h264
ffmpeg -f lavfi -i "color=c=lime:s=160x90:r=15:d=16" -pix_fmt yuv420p -c:v libx264 -profile:v baseline -movflags +faststart airplay-green.mp4
```

O teste exige que o emulador renderize a imagem vermelha, que o início do
AirPlay por URL encerre a conexão da retransmissão e que a imagem mude para
verde. As duas edições passaram no Android 5.1 x86_64. Os relatórios e as
capturas ficam nas pastas `legacy.general-relay-handoff-signed-api22` e
`legacy.nodownload-relay-handoff-signed-api22`. A edição geral passou também
no Android 4.2 ARMv7 com aceleração gráfica. O relatório e as capturas ficam
em `legacy.general-relay-handoff-signed-api17`.

No primeiro teste DE/AT no ARMv7, o envio de um IDR a cada 75 ms saturou a
fila do decodificador antes do primeiro quadro. O relatório é
`legacy.nodownload-relay-handoff-signed-api17/report.json`. O teste de troca
passou a enviar um IDR a cada 500 ms para isolar a transição. Com esse ritmo,
as duas edições voltaram a passar no Android 5.1 x86_64. Os relatórios têm
o sufixo `-api22-paced`. O DE/AT também passou na repetição em ARMv7 em
`legacy.nodownload-relay-handoff-signed-api17-paced`. A capacidade de
acompanhar o fluxo contínuo precisa de validação própria no aparelho físico.

O receptor da retransmissão passou a descartar a fila de vídeo saturada e
retomar no próximo IDR. A retomada descarta o estado do decodificador e pode
reaproveitar os parâmetros SPS/PPS dos quadros descartados. A fila continua
limitada a 16 quadros e 4 MiB. O teste unitário cobre os limites de quadros
e bytes, a espera pelo IDR e a recuperação desses parâmetros.
`:fireos3-runtime:testDebugUnitTest` passou com 91 testes. O `lintDebug`
do módulo terminou com 0 erros e 17 avisos.

Para verificar o APK depois de uma rajada, acrescente
`--relay-burst-fixture relay-blue.h264`. Use o mesmo comando do quadro
vermelho, com `color=c=blue` e o arquivo de saída `relay-blue.h264`.
O teste envia 96 quadros vermelhos em sequência e exige que a mesma conexão
renderize azul em seguida, antes da troca para o MP4 verde por AirPlay.
No Android 5.1 x86_64, o APK geral anterior encerrou a saída quando a fila
saturou. O APK geral corrigido renderizou as três cores e concluiu a troca.
Os relatórios estão em `legacy.general-relay-overflow-signed-api22-baseline`
e `legacy.general-relay-overflow-signed-api22-fixed`. O APK DE/AT corrigido
também passou no Android 4.2 ARMv7 em
`legacy.nodownload-relay-overflow-signed-api17`.

O APK geral corrigido abriu no Android 4.2 ARMv7 e renderizou o primeiro
quadro. Durante a rajada, o decoder registrou `H.264 decoder input stalled`
e a saída foi encerrada. O relatório é
`legacy.general-relay-overflow-signed-api17-ui-retry/report.json`.

A recuperação seguinte invalida também os quadros que já estavam no caminho
do decoder quando a fila foi descartada. Se a entrada ficar sem aceitar
quadros por um segundo, a retransmissão pode reiniciar o decoder e aguardar
um IDR. São até duas tentativas seguidas enquanto nenhum quadro é exibido.
O teste unitário verifica que um travamento referente à fila anterior
preserva os quadros de uma recuperação mais recente. Os 92 testes unitários
do módulo passaram. O APK geral assinado passou no Android 4.2 ARMv7 com
os mesmos quadros, inclusive o azul após a rajada. O relatório está em
`legacy.general-relay-stall-recovery-signed-api17/report.json`.
As duas edições também passaram nesse cenário no Android 5.1 x86_64,
nos relatórios `legacy.*-relay-stall-recovery-signed-api22/report.json`.
No Android 4.2 ARMv7, a primeira execução DE/AT excedeu o prazo antes
do primeiro quadro. A repetição com prazo de visualização maior passou
com o mesmo APK, registrando a rajada, a retomada e a troca para AirPlay em
`legacy.nodownload-relay-stall-recovery-signed-api17-retry/report.json`.

### APKs modernos da rodada atualizada

Os APKs modernos da rodada `refresh-0755208` passaram em Android 7.1,
9 e 11 x86_64 nas duas edições. O teste verificou abertura, seleção no
menu, interface de Ferramentas, pedido HTTP do vídeo AirPlay e parada.
Nos primeiros testes Android 9, a abertura excedeu o prazo ou a leitura
da interface aguardou uma janela estável que não chegou. A repetição usou tela
1280×720, densidade de 160 dpi e escalas de animação zeradas. Os relatórios
aprovados dessa repetição têm o sufixo `-api28-density160`.

Os seis APKs assinados 48–53 estão em
`outputs/fireos/coordinated/refresh-relay-stall`. O relatório
`verified-matrix-recovery.json` vincula cada SHA-256 à assinatura e aos
12 testes aprovados nas APIs 17, 22, 25, 28 e 30. A matriz cobre a abertura
e o AirPlay por URL nas duas edições. Os testes dos APKs legados também
cobrem a recuperação após a rajada da retransmissão e a troca de fonte.

### Compatibilidade do visualizador de fotos

O build legado voltou a gerar o visualizador compartilhado depois da mudança
que descarta imagens baixadas para seleções anteriores. No código gerado,
o carregador legado recebe a URL da requisição selecionada e preserva a
checagem que impede a exibição de uma foto da seleção anterior. As duas prévias
compilaram. O teste DLNA de abertura, exibição e controles da foto passou
no Android 4.2 x86 em `api17-x86-general-dlna-photo-refresh/report.json`.
Os APKs `legacy.general-photo-refresh.apk` e `legacy.nodownload-photo-refresh.apk`
passaram na verificação de assinatura, abertura, navegação e reprodução AirPlay
por URL no Android 5.1. Os SHA-256 constam em `legacy-photo-refresh-signed.json`.
