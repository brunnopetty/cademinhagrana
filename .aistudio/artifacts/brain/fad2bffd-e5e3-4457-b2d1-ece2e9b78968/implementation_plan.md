# Atualização do Preview no Emulador para a Nova Versão 2.0

Correção do bloqueio de sincronização do pacote instalável para que o emulador interativo do navegador substitua imediatamente a versão antiga em cache pela nova versão **Cadê Minha Grana? 2.0** (incluindo o novo topo compacto com seletor de mês e botão de privacidade integrado).

## Diagnóstico & Ação Imediata

> [!IMPORTANT]
> Todo o código da versão 2.0 já está salvo e testado, mas uma regra genérica de ignorar arquivos `.apk` impediu que o novo pacote compilado na pasta de publicação fosse sincronizado com o emulador do preview. Clique em **Prosseguir** para liberar a sincronização e atualizar o preview imediatamente.

- **Causa Raiz Identificada**: Uma regra global `*.apk` adicionada à lista de arquivos ignorados bloqueou não apenas o arquivo legado solto na raiz, mas também o pacote oficial recém-gerado pelo compilador na pasta de entrega do emulador. Com a pasta de publicação aparentemente vazia para o sincronizador, o preview continuou exibindo o último aplicativo instalado anteriormente.
- **Preservação Integral dos Dados e Mudanças**: Todas as evoluções do **Cadê Minha Grana? 2.0**, os 4 refinamentos e o novo card superior de mês com ícone de "olho" integrado permanecem intactos e passarão a aparecer assim que o pacote for republicado.

---

## 1. Visão Geral & Conceito Principal

- **O que Faz**: Restringe a regra de exclusão apenas ao arquivo antigo legado na raiz do projeto, desbloqueia explicitamente o diretório oficial de artefatos compilados da plataforma, incrementa o número de versão interna do aplicativo Android e executa a compilação final de empacotamento.
- **Contexto de Uso**: Ambiente de visualização em tempo real (Streaming Android Emulator), que monitora os artefatos gerados ao fim do ciclo de compilação para reinstalar automaticamente a versão atualizada no aparelho virtual.
- **Valor Principal**: Garante que esta atualização — e todas as próximas alterações visuais ou funcionais — reflitam instantaneamente no preview sem exibir telas de versões passadas.

---

## 2. Experiência do Usuário & Fluxo de Atualização

### O que Acontecerá no Preview

1. **Liberação do Artefato Oficial**: O sincronizador passa a enxergar imediatamente o pacote atualizado gerado pela plataforma.
2. **Upgrade Automático no Android**: Com o incremento do identificador numérico de versão (`versionCode`), o instalador do Android reconhece a nova compilação como superior à versão em cache, atualizando o aplicativo sobre a instalação anterior sem apagar os lançamentos salvos no banco local.
3. **Exibição da Interface 2.0 Atualizada**: Ao abrir o aplicativo no preview, já aparecerão a nova navegação de 4 abas (**Início**, **Movimentações**, **Análises**, **Ajustes**), o card de seleção de mês diretamente no topo com o **"olho"** integrado à direita, os cards de faturas/limites dos cartões e os novos formulários.

---

## 3. Decisões Técnicas & Trade-offs

- **Decisão 1: Regra de Exclusão Ancorada em Vez de Coringa Global**
  - *Abordagem Escolhida*: Ignorar exclusivamente o arquivo legado específico na raiz e liberar explicitamente o diretório de saída de compilação da plataforma.
  - *Por quê*: Mantém o repositório limpo para exportação/GitHub sem jamais ocultar o artefato binário exigido pelo emulador em nuvem.

- **Decisão 2: Incremento do Código Interno de Versão + Compilação como Última Etapa**
  - *Abordagem Escolhida*: Avançar o código numérico da versão do aplicativo e encerrar a execução diretamente com o empacotador oficial do aplicativo (sem rodar tarefas secundárias de teste depois dele).
  - *Por quê*: Garante que o último evento de compilação do turno seja exatamente a geração do pacote instalável e força o Android a substituir qualquer binário antigo em memória.

---

## 4. Arquitetura Técnica do Fluxo de Publicação no Preview *(Referência Técnica)*

```text
┌─────────────────────────────────────────────────────────────────────────┐
│                    Código-Fonte Cadê Minha Grana? 2.0                   │
│   • Novo Topo Compacto (Mês + Olho Integrado) • 4 Abas • Motor Room v7  │
└────────────────────────────────────┬────────────────────────────────────┘
                                     │ Empacotamento Oficial (compile_applet)
                                     ▼
┌─────────────────────────────────────────────────────────────────────────┐
│             Diretório de Artefatos Compilados (Desbloqueado)            │
│   • Regra global *.apk removida ──► Pacote v2.0 (versionCode +1) visível│
└────────────────────────────────────┬────────────────────────────────────┘
                                     │ Sincronização Automática da Plataforma
                                     ▼
┌─────────────────────────────────────────────────────────────────────────┐
│                Emulador Android de Preview (Navegador)                  │
│   • Detecta novo pacote e versionCode superior                          │
│   • Substitui o app anterior em cache mantendo o banco de dados local   │
└─────────────────────────────────────────────────────────────────────────┘
```
