# CampusFlow — api-gateway (infraestrutura)

Porta única de entrada do CampusFlow: roteia as chamadas do Front-end Angular para os microsserviços e aplica o filtro inicial de JWT. Substitui o papel de "servidor único" do monólito original, que usava sessão com cookie e CSRF.

## Papel na arquitetura

O `api-gateway` é o **único ponto exposto** ao Front-end. Ele resolve o destino de cada rota pelo nome do serviço no Eureka (`lb://nome-do-servico`), valida o token JWT antes de encaminhar e repassa a identidade do usuário aos serviços por cabeçalhos. É *stateless*: não possui banco de dados, não guarda sessão e não executa regra de negócio.

## Stack

- Java 17 + Spring Boot 3.5.16
- Spring Cloud 2025.0.3
- Spring Cloud Gateway Server WebFlux (reativo)
- Eureka Client + LoadBalancer
- JJWT 0.12.6 (validação HS256)
- Spring Boot Actuator (health e rotas)
- Gradle (Kotlin DSL)
- Sem persistência

## Funcionalidades

- Rotear `/auth/**`, `/academic/**`, `/people/**`, `/spaces/**`, `/scheduling/**`, `/requests/**`, `/audit/**` e `/reports/**` para os microsserviços correspondentes.
- Balancear a carga entre as instâncias registradas no Eureka.
- Validar o JWT (assinatura e expiração) antes de encaminhar qualquer rota protegida.
- Responder `401` em JSON quando o token estiver ausente, inválido ou expirado.
- Liberar sem token apenas as rotas públicas configuradas.
- Remover cabeçalhos `X-User-*` enviados pelo cliente (anti-falsificação) e recriá-los a partir das claims do token.
- Aplicar CORS de forma centralizada para o Front-end Angular e eliminar cabeçalhos CORS duplicados vindos dos serviços.

## Rotas (via Gateway)

| Rota externa | Serviço (Eureka) | Caminho enviado ao serviço |
|---|---|---|
| `/auth/**` | `auth-service` | igual ao recebido |
| `/academic/**` | `academic-service` | igual ao recebido |
| `/people/**` | `people-service` | igual ao recebido |
| `/spaces/**` | `space-service` | `/spaces/rooms` → `/api/rooms` |
| `/scheduling/**` | `scheduling-service` | `/scheduling/classes` → `/api/classes` |
| `/requests/**` | `request-service` | `/requests/55/history` → `/api/requests/55/history` |
| `/audit/**` | `audit-service` | igual ao recebido |
| `/reports/**` | `report-service` | `/reports/management` → `/api/reports/management` |
| GET | `/actuator/health` | próprio gateway (público) |

Rotas públicas (sem token): `/auth/login` e `/actuator/health`. Todas as demais exigem `Authorization: Bearer <token>`; por isso `/auth/me`, por exemplo, continua protegida.

## Exemplos

### Chamada sem token

`GET /reports/management`

```http
HTTP/1.1 401 Unauthorized
Content-Type: application/json;charset=UTF-8

{ "message": "Entre novamente para continuar." }
```

### Chamada com token válido

`GET /reports/room-occupancy?semester=2027.1` com `Authorization: Bearer <jwt>`

O Gateway encaminha ao `report-service` a rota `/api/reports/room-occupancy?semester=2027.1` com estes cabeçalhos adicionais:

```http
X-User-Email: ana@campus.edu
X-User-Id: 7
X-User-Roles: TEACHER,STUDENT
X-Center-Id: 3
```

(`X-Teacher-Id` e `X-Student-Id` só são enviados se existirem no token.)

## Executar localmente

Pré-requisitos: JDK 17, Gradle (ou a IDE) e o `eureka-server` ativo na porta 8761. Os microsserviços de destino podem subir depois; as rotas passam a funcionar assim que eles se registrarem.

```powershell
gradle test
gradle bootRun
```

Configurações em `src/main/resources/application.yml`:

| Propriedade | Padrão | Descrição |
|---|---|---|
| `server.port` (`SERVER_PORT`) | `8080` | Porta do gateway |
| `eureka.client.service-url.defaultZone` (`EUREKA_URL`) | `http://localhost:8761/eureka/` | Endereço do Eureka |
| `app.jwt.secret` (`JWT_SECRET`) | segredo de desenvolvimento | Segredo HS256 (mínimo 32 caracteres), igual ao do auth-service |
| `app.jwt.public-paths` | `/auth/login`, `/actuator/health` | Padrões Ant que não exigem token |
| `spring.cloud.gateway.server.webflux.globalcors...allowedOrigins` (`APP_ORIGIN`) | `http://localhost:4200` | Origem permitida do Front-end |
| `spring.cloud.gateway.server.webflux.routes` | 8 rotas acima | Rotas, serviços de destino e filtros de reescrita |

Este serviço não usa banco de dados.

## Docker e Gateway

O `Dockerfile` gera a imagem em duas etapas e expõe a porta 8080. O `docker-compose.yml` da raiz sobe o Gateway depois do Eureka, com `EUREKA_URL`, `JWT_SECRET` e `APP_ORIGIN` por variável de ambiente. O Front-end Angular deve chamar **somente** o Gateway; as portas dos microsserviços não devem ser publicadas fora da rede interna, pois eles confiam nos cabeçalhos `X-User-*` e só o Gateway os preenche com segurança.

## Contratos externos e observações

Contrato do JWT (o `auth-service` deve emitir o token neste formato):

| Item | Detalhe |
|---|---|
| Algoritmo | HS256, segredo compartilhado `JWT_SECRET` (mínimo 32 caracteres) |
| `sub` | E-mail do usuário |
| `uid` | ID da conta |
| `roles` | Lista com `ADMIN`, `TEACHER` e/ou `STUDENT` |
| `centerId`, `teacherId`, `studentId` | Opcionais, usados nos escopos por centro/docente/discente |
| `exp` | Obrigatória na prática: tokens expirados são recusados |

Pontos a confirmar com a equipe:

- **Nomes dos serviços:** `space-service`, `request-service` e `report-service` seguem o README do `report-service`; `auth-service`, `academic-service`, `people-service` e `audit-service` são suposições. O `spring.application.name` de cada um deve ser igual ao `uri: lb://...` da rota.
- **Reescrita de caminhos:** as rotas de `/spaces`, `/scheduling`, `/requests` e `/reports` foram ajustadas aos caminhos internos `/api/...` declarados nos contratos desses serviços. `/auth`, `/academic`, `/people` e `/audit` seguem sem reescrita até que o contrato interno seja definido; se esses serviços usarem `/api/...`, adicione o filtro correspondente.
- **Autorização por perfil** (por exemplo, relatório só para `ADMIN`) continua nos serviços, a partir de `X-User-Roles`. O Gateway só autentica.
- **CORS:** os microsserviços não devem aplicar CORS próprio; o Gateway já faz isso.
- O endpoint `/actuator/gateway/routes` existe, mas exige token, pois só `/actuator/health` é público.

## Testes

`JwtAuthenticationFilterTest` cobre: token ausente (401), token expirado (401), token válido com repasse de `X-User-Email`, `X-User-Roles` e `X-Center-Id`, remoção de cabeçalhos forjados em rota pública e substituição de cabeçalhos forjados pelas claims do token. Testes de roteamento com os serviços reais precisam ser executados no ambiente Docker da equipe.
