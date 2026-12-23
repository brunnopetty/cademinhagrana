<div align="center">

<img src="docs/img/hero.png" alt="Cadê Minha Grana? — telas de Início, Análises e revisão de compra" width="100%">

<br>

![Android](https://img.shields.io/badge/Android-7.0%2B-3DDC84?logo=android&logoColor=white)
![Kotlin](https://img.shields.io/badge/Kotlin-2.2-7F52FF?logo=kotlin&logoColor=white)
![Jetpack Compose](https://img.shields.io/badge/Jetpack%20Compose-Material%203-4285F4?logo=jetpackcompose&logoColor=white)
![Room](https://img.shields.io/badge/Room-v10-5A3EDC)
![Versão](https://img.shields.io/badge/vers%C3%A3o-2.4.3-5A3EDC)

**Gerenciador financeiro pessoal para Android, feito para funcionar offline.**<br>
Lançamentos, cartões, parcelas, orçamento e análises, sem criar conta e sem anúncios.

</div>

---

## Destaques

- **Compras do Nubank viram lançamentos prontos.** O app lê o aviso do Nubank, entende valor e estabelecimento e deixa a compra pronta para você revisar. Nada entra no extrato sem a sua confirmação.
- **Filtro por palavras.** Você escolhe o que conta como compra (por exemplo, "compra") e o que deve ser ignorado (oferta, desconto). Fatura e propaganda não viram gasto.
- **Cartões e parcelas de verdade.** Fechamento e vencimento por cartão, parcelas projetadas nos meses seguintes e limite usado por fatura.
- **Orçamento e análises.** Teto mensal com avisos, gráfico por categoria, evolução de 6 e 12 meses e destaques automáticos.
- **Antes de comprar.** Um simulador mostra como uma compra impacta o saldo, o orçamento e a fatura, sem registrar nada.
- **Seus dados ficam com você.** Banco local, backup com senha (AES-256), bloqueio por biometria ou PIN e exportação em CSV, PDF e imagem.
- **Gestos e design cuidados.** Troque de aba arrastando a tela, barra inferior de vidro com a aba atual em destaque, modo claro e escuro.

## Do aviso do Nubank ao extrato

<img src="docs/img/nubank.png" alt="Aviso capturado, revisão rápida e filtro por palavras" width="100%">

1. O Nubank avisa uma compra no seu celular.
2. O Cadê Minha Grana? confere o aviso contra o seu filtro e, se passar, guarda a compra numa fila protegida no aparelho.
3. Você abre **Revisar**, ajusta descrição, categoria, forma de pagamento e parcelas (o **X** no campo apaga o texto de uma vez) e confirma.

Como o filtro decide:

| Regra | Comportamento |
| --- | --- |
| Palavras para capturar | Basta uma delas aparecer no aviso. Lista vazia captura tudo que não for ignorado. |
| Palavras para ignorar | Vencem a lista de captura. Útil contra propaganda e ofertas. |
| Comparação | Ignora maiúsculas e acentos, vale a palavra inteira e aceita plural simples. |
| Testar | Cole o texto de um aviso e veja se ele passa, antes de depender disso. |

O app só lê notificações do pacote oficial do Nubank (`com.nu.production`) e só depois que você libera o acesso nas configurações do Android.

## Telas

<img src="docs/img/telas.png" alt="Extrato, Análises e Ajustes" width="100%">

<img src="docs/img/escuro.png" alt="Modo escuro: Início, Extrato, Análises e Revisão" width="100%">

> Os valores e nomes nas imagens são dados de exemplo, criados só para as capturas.

## Recursos

**Lançamentos**
- Despesas e receitas com categoria, forma de pagamento (Pix/débito ou cartão) e observações.
- Compras parceladas com cálculo exato em centavos (`Long`), sem erro de arredondamento.
- Divisão de despesas com outra pessoa e acerto posterior.
- Lançamentos recorrentes, com pausa e encerramento.
- Lembretes de contas.

**Cartões**
- Fechamento e vencimento configuráveis por cartão.
- Fatura atual e parcelas futuras por cartão.

**Análises**
- Orçamento global e por categoria, com aviso em 80% e 100%.
- Rosca por categoria, evolução mensal e projeção dos próximos meses.
- Destaques automáticos, calculados no próprio aparelho.

**Dados e segurança**
- Banco Room local, com migrações que preservam os registros.
- Backup em `.json` e `.db`, com senha opcional (AES-256-GCM, PBKDF2-HMAC-SHA256) e mesclagem sem duplicar.
- Google Drive opcional: o app só acessa o arquivo que ele mesmo criou.
- Bloqueio por biometria, credencial do aparelho ou PIN próprio, e proteção contra captura nos apps recentes.
- Exportação e importação de CSV (RFC 4180) com detecção de duplicados, relatório em PDF e em PNG.

**Atalhos**
- Widget de lançamento rápido na tela inicial.
- Navegação por gestos entre Início, Extrato, Análises e Ajustes.
- Em telas grandes (tablets e ChromeOS), a barra vira um `NavigationRail`.

## Tecnologia

| Camada | Escolha |
| --- | --- |
| Linguagem | Kotlin 2.2 |
| Interface | Jetpack Compose, Material 3 |
| Dados | Room (schema v10), KSP |
| Assíncrono | Coroutines e Flow |
| Tarefas em segundo plano | WorkManager |
| Notificações | `NotificationListenerService` |
| Build | Gradle 9.3, AGP 9.1, R8 |
| Testes | JUnit, Robolectric, Compose UI Test |
| SDK | `minSdk` 24, `targetSdk` 36 |

## Estrutura do projeto

```text
app/src/main/java/com/example/
├── MainActivity.kt          # casca do app, abas deslizantes e barra inferior
├── database/                # Room, repositório, backup, Drive, CSV e relatórios
├── domain/                  # regras de negócio puras: parcelas, faturas, divisão
├── nubank/                  # leitura, filtro, fila protegida e avisos de revisão
├── security/                # biometria, PIN e criptografia
├── ui/
│   ├── designsystem/        # componentes e tokens visuais
│   ├── home/ transactions/ analytics/ settings/ forms/ components/
│   └── theme/               # cores, tipografia e movimento
└── utils/
```

## Como compilar

Requisitos: **JDK 17 ou superior** e **Android SDK** com a plataforma 36.1.

### Chave de assinatura

O repositório **não** inclui o `debug.keystore` (ele está no `.gitignore`). Crie um na raiz do projeto:

```bash
keytool -genkeypair -v -keystore debug.keystore -alias androiddebugkey \
  -storepass android -keypass android -keyalg RSA -keysize 2048 -validity 10000 \
  -dname "CN=Android Debug,O=Android,C=US"
```

> **Importante:** o Android só aceita atualizar um app instalado se o APK novo tiver a **mesma assinatura**. Se você já usa o app e quer atualizar sem perder dados, use o seu `debug.keystore` original. Uma chave nova obriga a desinstalar antes, e os dados locais só voltam por backup.

### Gerar o APK

```bash
./gradlew :app:assembleOtimizado
```

O APK sai em `app/build/outputs/apk/otimizado/`. No Windows, dois cliques em `COMPILAR.bat` fazem o mesmo, criam o `local.properties` e oferecem instalar por USB.

Os tipos de compilação:

| Comando | Uso |
| --- | --- |
| `:app:assembleOtimizado` | Uso diário, otimizado pelo R8, ID `com.aistudio.gastospessoais.app.previa` |
| `:app:assembleDebug` | Desenvolvimento |
| `:app:assembleDebug -PcmgParallelInstall=true` | Instala ao lado do app principal |

### Testes

```bash
./gradlew :app:testDebugUnitTest
```

A suíte usa Robolectric. No Windows, parte dos testes que gravam arquivos ou abrem o SQLite nativo falha por limitações do ambiente (renomeação de arquivos e biblioteca nativa do Robolectric); isso já acontecia antes das últimas versões.

## Histórico de versões

| Versão | O que mudou |
| --- | --- |
| **2.4.3** | Limpeza interna: remove restos do Firebase (arquivos de configuração, plugin e automação do GitHub). O app não muda para quem usa. |
| **2.4.2** | Troca de aba arrastando a tela; a barra inferior mostra só o nome da aba atual; botão X para apagar a descrição na revisão do Nubank. |
| **2.4.1** | O APK de uso diário passa a ter sempre o ID `.previa`, o mesmo das versões anteriores (corrige a 2.4.0, que não atualizava). |
| **2.4.0** | Nova tela de revisão de compras do Nubank e filtro por palavras nas configurações. |
| **2.3.0** | Refinamento geral de design, fluidez e acabamento. |

Veja também o [`CHANGELOG.md`](CHANGELOG.md).

## Autor

Idealizado e desenvolvido por **Brunno Petty** ([@brunnopetty](https://github.com/brunnopetty)).
