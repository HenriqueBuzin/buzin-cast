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

### Descoberta e abertura automática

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

### Evidência CI de regressão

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

A aprovação de lançamento também exige o [gate independente](LEGACY_RELEASE_GATE.md).
