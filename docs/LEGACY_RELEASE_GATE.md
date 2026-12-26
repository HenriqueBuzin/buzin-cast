# Validação independente dos APKs antigos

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
com Fire OS 5, preservação de preferências e funcionamento da licença em
Live App Testing, assim como a atribuição manual de dispositivos na Amazon
e a validação no AFTM físico, continuam etapas de lançamento.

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

A matriz ampliada (a validar na CI) reutiliza o **mesmo APK** e APK de instrumentação em todos
os cenários, sem recompilar entre emuladores:

| API x86 | Cenários exigidos por edição |
| --- | --- |
| 17 | Sobre, Ferramentas, controles nativos, DLNA, FCast, gravação, download |
| 22 | Sobre, Ferramentas, controles nativos, DLNA, FCast, gravação, download |

O teste de Ferramentas verifica preparação/parada de gravação na edição geral
e ausência dos controles na DE/AT. A instrumentação também verifica
gravação/exportação real com mídia sintética e download local ou o bloqueio
regional, conforme a edição, nas duas APIs. FFprobe e FFmpeg são usados para verificar, de
forma independente, os pacotes/codecs e os 15 artefatos de download da geral.

O comando `tools/check_legacy_preview.py` exige 14 relatórios por edição (sete em cada API),
com SHA-256 do APK, pacote, API e resultado correspondente ao cenário. Os
casos instrumentados também são vinculados ao SHA-256 do APK de testes.
A gravação e os 15 MP4 da edição geral são vinculados aos respectivos
SHA-256. O gate exige as medições AAC (início, duração, cauda, lacuna e
repetição), hashes dos quadros B e erro de conversão, e reprova a presença
dos arquivos de gravação/download na edição DE/AT.
Não confundir essa evidência com o gate de release assinado acima, nem com
a cobertura completa dos demais protocolos e funções. A matriz é isolada
da CI dos quatro APKs publicados e não valida, por si só, o AFTM físico.
