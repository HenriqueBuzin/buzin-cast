# Materiais da Amazon Appstore

Preço autorizado: **gratuito**, sem anúncios, assinatura ou compras no app.
Distribuição: países e regiões elegíveis do console Amazon, somente Fire TV
Stick físicos com Fire OS. Nenhum VPKG Vega integra esta submissão.

- `listing.*.json`: textos da página, recursos, palavras-chave e instruções
  de teste para a revisão nas 15 localizações da ficha (incluindo inglês
  britânico e espanhol do México, além das 13 variantes de base).
- `review-instructions.en.txt`: instruções gerais de teste enviadas no
  rascunho 0.6.6, incluindo a separação regional e a integração Appstore.
- `deat/listing.en-US.json` e `deat/listing.de.json`: textos efetivamente
  conferidos na ficha regional, restrita à Alemanha e à Áustria.
- `images/icon-512.png`, `images/icon-114.png` e
  `images/fire-tv-icon-1280x720.png` usam a nova identidade aprovada em
  28/dez/2026: símbolo B grafite sobre laranja com as duas ondas de
  transmissão, assinatura visual BUZIN (branco) e Cast (laranja) e fundo grafite sólido `#1A1A1A`
  igual à letra B, com círculos concêntricos discretos centralizados em cada
  peça e composições próprias para formato quadrado
  (dois círculos) e horizontal (três círculos). A versão simplificada do B é reservada à interface interna.
- `images/fire-tv-background-1920x1080.png`: fundo grafite com os círculos
  da identidade, sem monogramas, títulos ou logos. A arte da ficha foi atualizada localmente;
  a publicação depende da revisão da próxima versão.
- `images/screenshots/pt-BR`: capturas nativas 1920×1080 do APK principal
  0.6.3/código 28 de produção, no Fire TV Stick AFTMM/API 25 do quarto,
  em 6 de novembro de 2026. Reencodificação RGB24 sem recorte, montagem,
  mudança de interface ou conteúdo pessoal. A interface está em português.
- `images/screenshots/normal/<localidade>`: capturas atuais da versão 0.6.6
  em inglês US/AU/GB/IN, alemão, espanhol ES/MX, francês, italiano, japonês
  e português brasileiro. Cada conjunto contém início, configurações e
  Sobre, sem Diagnóstico no menu. O conjunto sueco adicional valida a
  tradução dentro do app; o console não oferece uma localização sueca de
  imagens.
  As variantes inglesas usam a mesma tradução do app; as capturas atuais
  são nativas, com o foco do controle no menu lateral. No Sobre, Fechar
  recebe o foco e o menu ao fundo mantém apenas o preenchimento do item ativo.
- `images/screenshots/deat/<localidade>`: capturas da edição regional
  0.6.5-nodownload em alemão e inglês US (padrão obrigatório do console).
  As capturas regionais foram refeitas no Stick da cozinha, autorizado pelo
  usuário, em 15/nov/2026. Foram salvas em PNG RGB
  1920×1080, sem composição ou tradução artificial sobre a imagem.
- [Política de privacidade em português e inglês](../../docs/PRIVACY.md).

Para regenerar os formatos gráficos a partir das capturas originais locais:

Para instalar, capturar e remover as variantes automaticamente em um Stick
livre e autorizado via ADB, use `tools/Test-FireStick.ps1 -Fire quarto` ou
`-Fire <IP:5555>`. O padrão `-Suite all` captura os idiomas das duas edições
com APKs auxiliares locais e testa as quatro variantes finais compatíveis
com a API do dispositivo. `-Suite store` executa apenas os idiomas;
`-Suite production` testa os quatro APKs finais no idioma do sistema.
O processo usa as setas do controle para mostrar o foco no menu e Fechar
no Sobre, aguarda estabilização visual e rejeita imagens vazias ou sem foco.
Os resultados e `report.json` ficam em `outputs/firestick-captures`.
Revisão visual continua necessária antes de substituir imagens da loja.
O padrão desinstala os dois pacotes ao terminar e apaga seus dados locais;
`-RestoreProduction` reinstala a edição geral 0.6.6 no final. O modo store
exige os dois `buzin-capture-*.apk` auxiliares; eles nunca devem ser enviados
à loja. Nenhum comando desse script altera automaticamente o console Amazon.

```powershell
powershell.exe -NoProfile -File ./tools/PrepareAmazonAssets.ps1 -CaptureDirectory '<pasta com as três capturas>'
```

Use “Buzin Cast” como título da ficha e descreva o espelhamento como
funcionalidade. iPhone, iPad e Mac aparecem como referências de
compatibilidade. Os textos comuns às edições descrevem apenas os recursos
disponíveis em ambas, incluindo recepção experimental de mídia e
retransmissão ao vivo. A edição restrita desabilita download de mídia e
gravação local. Não anunciar catálogo de filmes/canais, acesso a conteúdo
protegido, Google Cast certificado, suporte Vega, desempenho/4K garantidos
ou teste físico em todos os modelos selecionados.

O console atribui um APK por modelo dentro de cada ficha. Para a distribuição
da edição restrita na Alemanha e na Áustria, a ficha regional usa o pacote
`com.buzincast.tv.deat` e uma chave pública Appstore própria. A ficha
principal usa `com.buzincast.tv` e exclui os dois países.

Para gerar os APKs regionais, use `-PbuzinRegionalAppstoreAssets=<diretório>`
com um diretório que contenha apenas o `AppstoreAuthenticationKey.pem` da
ficha regional. Essa opção desativa download e gravação. Use também
`-PbuzinLegacy=true` para Fire OS 5. Ao alternar entre chaves em um mesmo
checkout, execute `:app:mergeReleaseAssets --rerun :app:assembleRelease`
e confira a chave dentro de cada APK antes de subir ao console.

Fontes de requisitos: [detalhes da loja](https://developer.amazon.com/docs/app-submission/appstore-details.html)
e [privacidade](https://developer.amazon.com/docs/app-submission/appstore-privacy-labels.html).
