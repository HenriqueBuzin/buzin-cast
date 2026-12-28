# Validação independente dos APKs antigos

**Nenhuma atualização de loja é permitida antes da paridade integral** com
as versões atuais correspondentes. Consulte [LEGACY_PARITY.md](LEGACY_PARITY.md).

Esta frente cobre apenas os dois candidatos nativos para o Fire TV Stick de
1ª geração (AFTM, Fire OS 3/API 17 e Fire OS 5/API 22). O plano compartilhado
`gradle/fireos-release.properties` é a fonte dos códigos e versões; atualmente:

| Edição | Pacote de loja | Versão | Código |
| --- | --- | --- | --- |
| Geral | com.buzincast.tv | 0.6.7-legacy | 48 |
| DE/AT | com.buzincast.tv.deat | 0.6.7-legacy-nodownload | 49 |

As prévias de desenvolvimento usam pacote separado, código 1 e assinatura
de debug. Não devem substituir os APKs oficiais e não são evidência de upgrade.

## Conferir a identidade e o caminho de atualização

Obter os quatro APKs **efetivamente publicados** e os dois novos candidatos
assinados pelo mantenedor. Usar os arquivos reais, não versões reconstruídas
a partir do fonte. Compare cada candidato apenas com os APKs da mesma ficha
da Appstore. O verificador mantém a numeração compartilhada intacta e exige
API mínima 17, biblioteca ARMv7, pacote/versão corretos, ausência de depuração,
assinatura válida desde API 17 e, para os APKs anteriores, assinatura
correspondente e código de versão inferior ao novo candidato.

Exemplo (Bash, com JDK, aapt e apksigner da instalação Android disponíveis):

```bash
python3 tools/check_legacy_release.py \
  --general outputs/fireos/coordinated/legacy.general.apk \
  --nodownload outputs/fireos/coordinated/legacy.nodownload.apk \
  --aapt "$ANDROID_HOME/build-tools/37.0.0/aapt" \
  --apksigner-jar "$ANDROID_HOME/build-tools/37.0.0/lib/apksigner.jar" \
  --previous compat.general=/caminho/local/publicados/compat.general.apk \
  --previous compat.nodownload=/caminho/local/publicados/compat.nodownload.apk \
  --previous modern.general=/caminho/local/publicados/modern.general.apk \
  --previous modern.nodownload=/caminho/local/publicados/modern.nodownload.apk \
  --require-previous \
  --smoke legacy.general=/caminho/local/smoke/general-api17.json \
  --smoke legacy.general=/caminho/local/smoke/general-api22.json \
  --smoke legacy.nodownload=/caminho/local/smoke/nodownload-api17.json \
  --smoke legacy.nodownload=/caminho/local/smoke/nodownload-api22.json \
  --require-smoke \
  --output outputs/fireos/coordinated/legacy-release-gate.json
```

Os relatórios de smoke devem ser os do `tools/test_legacy_store.py`
(veja [FIREOS_RELEASE.md](FIREOS_RELEASE.md)), executados com os APKs assinados
exatos, em API 17 e 22. O verificador compara o SHA-256, pacote, certificado,
API e resultado do teste RTSP e da chave pública.

É possível conferir os candidatos sem os parâmetros opcionais; nesse
caso `status: pass` significa apenas que as verificações fornecidas passaram.
`legacyGateMet: true` exige os quatro APKs anteriores e os quatro cenários
de smoke. Não é sinônimo de autorização para publicar: `submissionReady`
permanece falso. O teste de instalação por cima do APK publicado no AFTM
com Fire OS 5, funcionamento da licença em Live App Testing, atribuição manual
de dispositivos na Amazon e validação no AFTM físico continuam etapas de
lançamento.

### Teste de atualização no Android 5.1 (API22)

Além dos testes de instalação limpa, o executor
`tools/test_legacy_upgrade.py` compara o APK **compat efetivamente publicado**
com o candidato legado da mesma edição. Usar um emulador local limpo API22
que exponha uma ABI nativa comum aos dois arquivos (normalmente ARMv7). O
APK anterior moderno exige API25 e não pode ser instalado nesse teste;
sua assinatura e numeração são conferidas no gate de identidade acima.

```bash
python3 tools/test_legacy_upgrade.py \
  --edition legacy.general \
  --previous-apk /caminho/local/publicados/compat.general.apk \
  --candidate-apk outputs/fireos/coordinated/legacy.general.apk \
  --adb "$ANDROID_HOME/platform-tools/adb" --adb-server-port 5037 \
  --serial emulator-5554 --abi armeabi-v7a \
  --aapt "$ANDROID_HOME/build-tools/37.0.0/aapt" \
  --apksigner-jar "$ANDROID_HOME/build-tools/37.0.0/lib/apksigner.jar" \
  --output outputs/fireos/legacy-upgrade-general
```

Executar também com `--edition legacy.nodownload`, os APKs correspondentes
e `--output outputs/fireos/legacy-upgrade-nodownload`. O executor recusa um
dispositivo físico, API diferente de 22, ABI incompatível, assinatura diferente,
código que não aumente ou pacote da loja já instalado. O teste instala o APK
publicado e grava seis valores pela interface protegida. Confere nome,
porta, 24 FPS, overscan ligado, ALAC ligado e AAC desligado no
`LIST_SETTINGS` antes e depois de `adb install -r`. Também verifica
versão, UID, data da instalação e o RTSP real nas duas versões, incluindo
nome, porta, FPS, período de atualização, overscan e continuidade de
`deviceID` e `pk`. Só o legado comprova a seleção de codecs também pelos
bits do RTSP. O relatório usa identificadores de comparação válidos
apenas durante o teste, sem registrar o MAC ou a chave pública em claro.
O executor remove somente a instalação criada pelo teste, sem limpar dados
entre versões, forçar downgrade ou usar chaves de assinatura privadas.
Essa amostra ainda não cobre a migração de todas as preferências.

Acrescentar ao comando de verificação de release:

```bash
--upgrade legacy.general=outputs/fireos/legacy-upgrade-general/report.json \
--upgrade legacy.nodownload=outputs/fireos/legacy-upgrade-nodownload/report.json \
--require-upgrade
```

O relatório `emulatorUpgradeComplete` exige as duas substituições aprovadas,
com os SHA-256 exatos dos APKs, certificado, API22, mesma identidade instalada
e as seis preferências preservadas, com a mesma identidade AirPlay. `upgradeGateMet` também exige o gate de
identidade e os quatro smokes de instalação limpa. Ausência dos relatórios
não é evidência de atualização; `submissionReady` continua falso. A
validação de licença e do AFTM físico permanece separada.

Não enviar senhas, chaves privadas, keystores ou APKs de produção ao Git.
Se algum código de versão publicado ou certificado divergir, interromper a
publicação e revisar o plano com as demais frentes, não forçar downgrade.

## Verificações automatizadas sem credenciais

```bash
python3 -m unittest discover -s tools -p 'test_check_legacy_*.py' -v
bash ./gradlew -PbuzinFireOsLegacy=true :fireos3-runtime:testDebugUnitTest \
  :fireos3-runtime:lintDebug :fireos-legacy:testDebugUnitTest \
  :fireos-legacy:lintDebug :fireos-legacy:assembleDebug \
  :fireos-legacy:assembleDebugAndroidTest
bash ./gradlew -PbuzinFireOsLegacy=true -PbuzinNoDownload=true \
  :fireos-legacy:testDebugUnitTest :fireos-legacy:lintDebug \
  :fireos-legacy:assembleDebug :fireos-legacy:assembleDebugAndroidTest
```

A CI exclusiva dos APKs antigos usa as duas variantes de desenvolvimento,
compila o runtime API17 com NDK r23c, executa testes unitários e lint. A [primeira matriz aprovada](https://github.com/HenriqueBuzin/buzin-cast/actions/runs/51949415590)
comprovou build, Sobre e controles nativos em x86/API17 para as duas edições.

A matriz de prévia reutiliza o **mesmo APK** e o mesmo APK de instrumentação
em todos os cenários de cada edição, sem recompilar entre emuladores.
O script `tools/ci_legacy_preview.sh` executa 17 cenários em cada API
x86 (17 e 22).

| Cenários | Evidências exigidas |
| --- | --- |
| `about`, `tools` | Identidade da prévia, inicialização, telas Sobre e Ferramentas e disponibilidade de gravação por edição |
| `appearance` | Temas claro, escuro e automático, persistência após reabrir o app, foco do controle e continuidade da conexão RTSP |
| `settings` | As 45 preferências públicas e seus padrões, entradas inválidas, atualização em tempo real da tela e do RTSP, continuidade da conexão e persistência após reinício |
| `discovery`, `controls` | Wi-Fi opcional no pacote instalado, simulação sem serviço Wi-Fi, USB exclusivo, abertura por conexão, busca de áudio por toque e OK, cancelamento, troca de emissor e barras de volume da TV e do emissor com retorno DACP |
| `metadata` | Capa antes do título, duração desconhecida e acima de uma hora, posição, pausa, retomada e troca de emissor com captura da tela nativa e SHA-256 do PNG |
| `media_settings`, `orientation` | Vídeo e áudio, calibração, diagnósticos, decodificação HEVC e modos de exibição anunciados |
| `advertisement` | Respostas DNS-SD e RTSP, codecs, PCM, atraso, overscan, oferta H.265 e recuperação em AVC quando aplicável |
| `hevc_transport` | Relay BZCAST02 autenticado, mudança ou rejeição de codec, retomada em AVC e gravação HEVC conforme a edição e o dispositivo |
| `dlna`, `fcast` | Descoberta, controles, mídia e encerramento dos protocolos. O FCast também verifica título, busca por toque e direcional, tempo restante, velocidade, salto de silêncio e troca de mídia durante o gesto ou com o seletor aberto |
| `url_service` | HTTP, foco e seleção de velocidade em pausa, legendas SRT e WebVTT, fechamento após Voltar, erro HTTP e Stop, conexão RTSP preservada e retomada de áudio nativo |
| `native_url` | AirPlay por HTTP, passagem de áudio ALAC ativo para o player de vídeo, MP4, HLS, AAC, listas FCUP pelo canal reverso, gestos, foco e ocultação dos controles, quatro modos de exibição, zoom por pinça, confirmação da posição e encerramento |
| `recording`, `download` | Gravação, parada pela notificação, rejeição de ações antigas, reprodução, exportação, download e conversão na edição geral, bloqueio das funções na DE/AT |

O comando `tools/check_legacy_preview.py` exige 34 relatórios por edição,
68 para o par. Cada relatório deve identificar o APK pelo SHA-256, pacote,
API e cenário. Nos casos instrumentados, o hash do APK de testes também
deve corresponder. Para `url_service` e `native_url`, o verificador confere o
SHA-256 do log de instrumentação, o código de saída e a presença de um único
resultado por verificação obrigatória. Também confere as evidências de rede, os hashes
das gravações e dos 15 MP4 da edição geral, a temporização AAC, os quadros B
e o erro de conversão. A presença de artefatos de gravação ou download na
DE/AT reprova a matriz.

O campo `hevc_capture_path` distingue a sessão nativa (`native_session`) da
entrada direta no gravador (`synthetic_sink`). Na edição geral, quando o
receptor anuncia HEVC no modo testado, a sessão nativa é obrigatória. A
entrada direta só cobre o gravador quando há decodificação local sem oferta
nativa naquele modo. O relatório também identifica API incompatível,
ausência de decoder ou restrição regional. FFprobe e FFmpeg conferem os
arquivos produzidos. O envio de quadros sintéticos pelo JNI deixa pendente
a validação ponta a ponta com um emissor AirPlay real.

Esta matriz é isolada da CI dos quatro APKs publicados. A aprovação de
lançamento continua condicionada aos APKs assinados, à preservação dos
dados em atualização, à validação física no AFTM e à paridade integral.
