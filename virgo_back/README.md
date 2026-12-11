# VIRGO Web - Backend

Backend para acompanhar movimentações de processos judiciais e manter o histórico de consultas da equipe de monitoramento de processos prioritários da AGU/PGF.

Java 25, Spring Boot, Spring Security, integração SOAP com PJe, PostgreSQL e Flyway. Versões em [pom.xml](pom.xml).

## Setup

O script de setup é para **Windows/PowerShell**. Antes de poder executar:

* Instale o **JDK 25** e o **PostgreSQL**, com o serviço iniciado e a senha administrativa disponível
* Tenha acesso à internet para baixar Maven e dependências
* Abra o terminal na pasta interna `virgo\_back`, onde estão `pom.xml` e `mvnw.cmd`

```powershell
.\\scripts\\setup.ps1
```

O script verifica o Java, baixa o Maven pelo Wrapper, cria o usuário e o banco local quando ausentes, verifica a conexão, gera um certificado HTTPS e executa os testes locais. Não altera senhas de usuários existentes nem apaga dados. Não é necessário instalar Maven ou Docker.

Configuração fica em `%USERPROFILE%\\.virgo-dev`, com senhas protegidas pelo Windows para o mesmo usuário e máquina. A senha administrativa não é salva. As variáveis globais do Windows não são alteradas.

Se as ferramentas não forem encontradas, informe os caminhos da instalação usando:

```powershell
.\\scripts\\setup.ps1 -JavaHome 'C:\\Program Files\\Java\\jdk-25' -PsqlPath 'C:\\Program Files\\PostgreSQL\\17\\bin\\psql.exe'
```

|Opção|Uso|
|-|-|
|`-TestsOnly`|Executa somente a preparação Java/Maven e os testes, sem exigir PostgreSQL instalado|
|`-SkipTests`|Prepara o ambiente e empacota sem executar testes|
|`-DatabasePort`, `-DatabaseName`, `-DatabaseUser`|Padrões: `5432`, `virgo`, `virgo\_dev`|
|`-AdminUser`, `-HttpsPort`|Padrões: `postgres`, `8443`|

Pode executar novamente para reutilizar a configuração. Se houver falha, corrija a causa e repita com os mesmos parâmetros. Se a política do Windows bloquear scripts, use `Set-ExecutionPolicy -Scope Process RemoteSigned` para liberar o terminal atual.

## Executar e desenvolver

```powershell
.\\scripts\\dev.ps1
```

O script carrega as variáveis do Java, banco e HTTPS e inicia a aplicação. O Flyway aplica as migrações automaticamente. Acesse `https://localhost:8443/api/sessao/csrf` e aceite o certificado local no cliente utilizado. Encerre com `Ctrl+C`.

Para executar pela IDE, abra o `pom.xml`, selecione **JDK 25** para o projeto e Maven e carregue as variáveis antes de iniciar a IDE a partir desse terminal:

```powershell
.\\scripts\\dev.ps1 -LoadOnly
```

O backend não tem página inicial. Login real exige credenciais PJe e acesso autorizado à rede do tribunal, incluindo VPN quando necessária. Não existe usuário de desenvolvimento pré-configurado. Cookies de sessão exigem HTTPS, e alterações exigem CSRF. Obtenha o token em `/api/sessao/csrf` antes do login e novamente após login/logout.

## Testar

```powershell
.\\scripts\\setup.ps1 -TestsOnly
```

Com Java já configurado, também pode executar diretamente:

```powershell
.\\mvnw.cmd '-DexcludedGroups=pje-live' clean test
```

Os testes locais usam PostgreSQL temporário e dados sintéticos. Não acessam o PJe nem o banco de desenvolvimento. Resultados ficam em `target/surefire-reports`.

Para testes específicos e o teste opcional com PJe real, consulte [o guia de testes](src/test/README.md).

## Manutenção

* Configuração PJe: [application.properties](src/main/resources/application.properties). Não versione senhas nem habilite logs de conteúdo SOAP com credenciais reais
* Banco: acrescente novas [migrações](src/main/resources/db/migration), sem editar versões já aplicadas

