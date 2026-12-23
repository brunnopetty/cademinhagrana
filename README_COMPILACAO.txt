CADE MINHA GRANA? 2.4.2 - COMPILACAO NO WINDOWS

1. Extraia o ZIP inteiro para uma pasta (de preferencia um caminho curto, ex.: C:\CMG).
2. Tenha JDK 17 ou superior instalado.
3. Tenha o Android SDK instalado (Platform 36.1 e Build-Tools compativeis).
   O Android Studio nao precisa ficar aberto.
4. De dois cliques em COMPILAR.bat.

O script:
  - localiza Java e Android SDK e cria o local.properties sozinho;
  - compila com a MESMA assinatura (debug.keystore) e o MESMO ID do app;
  - gera Cade_Minha_Grana_2.4.2.apk na pasta do projeto;
  - se houver celular conectado via USB (depuracao ativada), oferece instalar.

IMPORTANTE - ATUALIZAR SEM PERDER DADOS:
  Nao apague o arquivo debug.keystore. Ele e a assinatura do app.
  Com ele, o Android trata o APK como ATUALIZACAO (versionCode 29 > 28).

Versao do app: 2.4.2 (versionCode 29)
Tipo de compilacao: otimizado (R8, sem depuracao)
