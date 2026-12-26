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
| Vídeo e áudio | Resolução explícita/automática/orientação, FPS, codecs anunciados, latência, SDR, volume, buffering, atraso, opções avançadas | Perfis e resolução efetiva parcial; opções e capacidade real pendentes |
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
  sem alterar o valor armazenado. A paridade específica de resolução dinâmica
  `auto`, `portrait` e `landscape` ainda está pendente.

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

### Evidência CI de regressão

No run 51956406833, a edição geral passou os 14 cenários anteriores e
DE/AT passou 13 de 14. A falha de FCast em API17 foi localizada no
`LegacyFcastScenario` ao decodificar um cabeçalho interrompido por EOF no
teste de encerramento de um frame recebido incompleto. O teste agora exige
EOF/reset de transporte dentro do prazo, remoção do cliente anterior e
handshake/ping de um novo cliente; não aceita um socket mantido aberto.
A correção ainda precisa passar no CI, assim como os novos cenários.

A aprovação de lançamento também exige o [gate independente](LEGACY_RELEASE_GATE.md).
