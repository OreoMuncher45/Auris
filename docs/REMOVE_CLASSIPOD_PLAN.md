# Plano de Remoção do Classipod

Este documento descreve o plano passo a passo para remover completamente o recurso **Classipod** do projeto Auris (incluindo interface, assets, configurações e referências).

## Checklist de Execução

- [x] **Passo 1: Remoção do pacote de UI do Classipod**
  - Removido diretório `app/src/main/java/com/music/bitchord/ui/classipod/`
- [x] **Passo 2: Remoção dos Assets e Recursos visuais/sonoros do Classipod**
  - Removido script `tool/check_classipod_parity.py`
- [x] **Passo 3: Remoção das Configurações e Preferências (AppSettings)**
  - Removido flows e chaves `classipodColorway`, `classipodClicks`, `classipodWheelSteps` de `AppSettings.kt`
- [x] **Passo 4: Atualização da MainActivity e Pontos de Entrada**
  - Removido bloco `if (appUi == CLASSIPOD)` e chamada a `ClassipodHost` em `MainActivity.kt`
- [x] **Passo 5: Limpeza de Documentação e Ferramentas Auxiliares**
  - Atualizado `README.md` e `strings.xml` removendo menções ao Classipod
- [ ] **Passo 6: Validação e Testes Finais**
  - Rodar o build (`./gradlew assembleDebug`) para garantir que nenhuma referência quebrada restou no código Kotlin/Compose
