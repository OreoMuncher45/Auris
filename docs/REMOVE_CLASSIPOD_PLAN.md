# Plano de Remoção do Classipod

Este documento descreve o plano passo a passo para remover completamente o recurso **Classipod** do projeto Auris (incluindo interface, assets, configurações e referências).

## Checklist de Execução

- [ ] **Passo 1: Remoção do pacote de UI do Classipod**
  - Remover o diretório `app/src/main/java/com/music/bitchord/ui/classipod/` e todos os seus arquivos (Hosts, Themes, Clicks, CoverFlow, Browse, Player, etc.).
- [ ] **Passo 2: Remoção dos Assets e Recursos visuais/sonoros do Classipod**
  - Remover arquivos de som de clique (`ipod_click.wav` ou similares se presentes).
  - Remover referências a ícones e fontes exclusivas do Classipod se não utilizadas pelo restante do app.
- [ ] **Passo 3: Remoção das Configurações e Preferências (AppSettings)**
  - Limpar de `AppSettings.kt` as chaves, flows e funções relacionados ao Classipod (`classipodColorway`, `classipodClicks`, `classipodWheelSteps`, etc.).
  - Remover o enum `AppUi.CLASSIPOD` de `AppSettings.kt` (ou refatorar se necessário para manter apenas o padrão BitChord).
- [ ] **Passo 4: Atualização da MainActivity e Pontos de Entrada**
  - Remover a verificação condicional de `AppUi.CLASSIPOD` e a chamada a `ClassipodHost` em `MainActivity.kt`.
- [ ] **Passo 5: Limpeza de Documentação e Ferramentas Auxiliares**
  - Atualizar `README.md` removendo menções ao Classipod.
  - Remover scripts de verificação de paridade ou ferramentas relacionadas, como `tool/check_classipod_parity.py`.
- [ ] **Passo 6: Validação e Testes Finais**
  - Rodar o build (`./gradlew assembleDebug`) para garantir que nenhuma referência quebrada restou no código Kotlin/Compose.
