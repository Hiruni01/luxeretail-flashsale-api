# Deploying LuxeRetail on the AWS Free Plan (A to Z)

This runbook deploys all five services (api-gateway, inventory, order, payment,
notification) on **Amazon ECS** using **EC2 capacity** instead of Fargate. On the
Free plan, Fargate and Multi-AZ RDS may be blocked or may use up credits fast.
EC2 `t3.small` instances are listed as Free-plan eligible.

Everything else stays the same: ECS services, task definitions, rolling deploys
from `deploy.yml`, OIDC, ECR, the ALB and RDS PostgreSQL. To move to Fargate
later, you only change the launch type. No code or pipeline changes.

**Region:** `ap-south-1` (Mumbai). Use it on every page.
**Naming:** `deploy.yml` finds resources by name. Use the names exactly as written.

| Thing | Name |
|---|---|
| ECS cluster | `luxeretail-cluster` |
| Task definition family | `luxeretail-<service>` |
| Container name | `<service>` (for example `inventory-service`) |
| ECS service | `luxeretail-<service>` |
| ECR repository | `luxeretail/<service>` |
| Load balancer | `luxeretail-alb` |

---

## How it fits together

```
Internet ──► ALB (public subnets, port 80)
               │  target group: api-gateway, dynamic host ports
               ▼
   ECS cluster: Auto Scaling group of t3.small (public subnets, public IP, no NAT)
   ┌──────────────────────────────────────────────────────────────┐
   │ api-gateway ─► inventory-service / order-service /           │
   │                payment-service / notification-service        │
   │ (ECS Service Connect gives each one a DNS name,              │
   │  for example http://inventory-service:8081)                  │
   └──────────────────────────────────────────────────────────────┘
               │ 5432, TLS
               ▼
   RDS PostgreSQL db.t4g.micro (private subnets, not public)
```

- **Bridge networking + Service Connect.** On a t3.small, `awsvpc` mode fits
  only 2 tasks, because each task needs its own network interface. Bridge mode
  lets 3 or more tasks share one instance. Service Connect gives services
  stable names to call each other.
- **No NAT gateway** (it costs about $1 a day). Instances sit in the public
  subnets with a public IP so they can pull images from ECR. Their security
  group only accepts traffic from the ALB and from each other.

---

## Part 0: Before you start

1. Sign in as your IAM admin user, not root, and select **Asia Pacific (Mumbai)**.
2. **Billing → Budgets → Create budget → Zero spend budget** with your email.
3. Know your Free-plan limits:
   - The plan ends after 6 months or when the credits run out, whichever comes first.
   - Check your balance under **Billing and Cost Management → Credits**.
4. Fix in this repo (already done in this copy): `trivy-action` is pinned to
   `0.35.0`. The old `0.28.0` tag was deleted after the March 2026 supply-chain
   attack, so the pipeline would fail.

**Running cost, paid from credits (approximate):**

| Item | Per hour |
|---|---|
| 2 × t3.small | about $0.045 |
| RDS db.t4g.micro | about $0.02 |
| ALB | about $0.025 |
| Public IPv4 addresses (about 4) | about $0.02 |
| **Total** | **about $0.11 an hour, roughly $2.60 a day** |

Scale to zero (Part 11) when you are not demoing.

---

## Part 1: Network

**VPC → Create VPC → VPC and more**

| Setting | Value |
|---|---|
| Name tag auto-generation | `luxeretail` |
| IPv4 CIDR | `10.20.0.0/16` |
| Number of AZs | **2** |
| Public subnets | **2** |
| Private subnets | **2** |
| NAT gateways | **None** |
| VPC endpoints | **S3 Gateway** |
| DNS hostnames / resolution | both enabled |

→ **Create VPC**. The wizard creates the subnets, the Internet Gateway and the
route tables (public routes to the IGW, private routes stay local).

Then open each **public** subnet → **Actions → Edit subnet settings** → tick
**Enable auto-assign public IPv4 address** → Save.

### 1.1 Security groups

**VPC → Security groups → Create security group**, all in `luxeretail-vpc`.

**`luxeretail-alb-sg`**

| Inbound | Port | Source |
|---|---|---|
| HTTP | 80 | `0.0.0.0/0` |

**`luxeretail-ecs-sg`** (the EC2 instances; in bridge mode the tasks share it).
Create it with no inbound rules, save, then edit inbound rules:

| Inbound | Port | Source | Why |
|---|---|---|---|
| Custom TCP | `32768-65535` | `luxeretail-alb-sg` | ALB → dynamic container ports |
| All TCP | all | `luxeretail-ecs-sg` (itself) | service-to-service via Service Connect |
| SSH (optional) | 22 | My IP | debugging only |

**`luxeretail-rds-sg`**

| Inbound | Port | Source |
|---|---|---|
| PostgreSQL | 5432 | `luxeretail-ecs-sg` |

📸 Screenshot the inbound rules of all three groups.

---

## Part 2: Database (RDS PostgreSQL)

### 2.1 Parameter group (forces TLS)
**RDS → Parameter groups → Create parameter group**
- Engine type PostgreSQL, family **postgres16**, type DB Parameter Group, name `luxeretail-pg16`.
- Open it → **Edit** → `rds.force_ssl` = **1** → Save.

### 2.2 Subnet group
**RDS → Subnet groups → Create**
- Name `luxeretail-db-subnets`, VPC `luxeretail-vpc`.
- Both AZs, the **two private** subnets only.

### 2.3 Database
**RDS → Databases → Create database → Standard create**

| Setting | Value |
|---|---|
| Engine | PostgreSQL 16.x |
| Template | **Free tier** (forces Single-AZ, which is what the Free plan allows) |
| Identifier | `luxeretail-postgres` |
| Master username | `luxeadmin` |
| Credentials | **Managed in AWS Secrets Manager**. If the Free plan refuses it, choose Self managed and use Part 4.4's Parameter Store fallback. |
| Instance class | db.t4g.micro |
| Storage | 20 GiB gp3, storage autoscaling **off** |
| VPC | `luxeretail-vpc`, subnet group `luxeretail-db-subnets` |
| Public access | **No** |
| Security group | existing `luxeretail-rds-sg` (remove `default`) |
| **Additional configuration → Initial database name** | **`luxeretail`** (don't skip this) |
| DB parameter group | `luxeretail-pg16` |
| Backups | 1 day |
| Encryption | enabled |
| Performance Insights / Enhanced Monitoring | **off** (saves credits) |
| Deletion protection | off (so teardown is easy) |

→ **Create** (about 10 minutes). Record:
- **Endpoint**, for example `luxeretail-postgres.xxxx.ap-south-1.rds.amazonaws.com`
- **Secret ARN**: Configuration tab → Master credentials ARN

📸 Screenshot Connectivity and security (Publicly accessible: No) and the parameter group.

> **For the report.** All four data services share database `luxeretail`;
> Hibernate creates each service's own table. That is logical separation on one
> instance. Single-AZ is a Free-plan limit. In production, switch on Multi-AZ:
> the subnet group already spans two AZs, so no network change is needed.

---

## Part 3: ECR repositories

**ECR → Private registry → Repositories → Create repository**, five times:

```
luxeretail/api-gateway
luxeretail/inventory-service
luxeretail/order-service
luxeretail/payment-service
luxeretail/notification-service
```

For each repository: tag mutability **Mutable** (deploy.yml pushes `:latest`
too) and encryption AES-256.

Then:
- **Private registry → Features & settings → Scanning → Basic, scan on push, filter `*`**.
- Optional, per repository: **Lifecycle policy → expire when image count > 5**.

Record your registry prefix: `<ACCOUNT_ID>.dkr.ecr.ap-south-1.amazonaws.com`

---

## Part 4: IAM

### 4.1 EC2 instance role (lets each instance join the cluster)
**IAM → Roles → Create role → AWS service → EC2**
- Policies: **AmazonEC2ContainerServiceforEC2Role** and **AmazonSSMManagedInstanceCore**.
- Name: `luxeretail-ecs-instance`.

### 4.2 Task execution role (pulls images, reads the DB secret, writes logs)
**Create role → AWS service → Elastic Container Service → Elastic Container Service Task**
- Policy: **AmazonECSTaskExecutionRolePolicy**.
- Name: `luxeretail-task-execution`.
- Then **Add permissions → Create inline policy → JSON**:

```json
{
  "Version": "2012-10-17",
  "Statement": [
    {
      "Effect": "Allow",
      "Action": ["secretsmanager:GetSecretValue", "ssm:GetParameters"],
      "Resource": [
        "<RDS_SECRET_ARN>",
        "arn:aws:ssm:ap-south-1:<ACCOUNT_ID>:parameter/luxeretail/*"
      ]
    }
  ]
}
```
Name it `read-db-secret`.

### 4.3 Task role (used by the application)
Same trusted entity (ECS Task), with no policies. Name it `luxeretail-task`.
Add `AmazonSSMManagedInstanceCore` only if you want ECS Exec for debugging.

### 4.4 Fallback if Secrets Manager is blocked
**Systems Manager → Parameter Store → Create parameter**
- Name `/luxeretail/db-password`, type **SecureString**, value = your DB password.
- Standard parameters are free.
- In Part 7, use its ARN instead of the secret ARN.

### 4.5 GitHub OIDC provider
**IAM → Identity providers → Add provider → OpenID Connect**
- URL `https://token.actions.githubusercontent.com`
- Audience `sts.amazonaws.com`

### 4.6 GitHub deploy role
**IAM → Roles → Create role → Web identity**
- Provider `token.actions.githubusercontent.com`, audience `sts.amazonaws.com`.
- GitHub organization = your username, repository = your repo name, branch `main`.
- No managed policies. Name: `luxeretail-github-deploy`.
- Then add an inline policy `deploy`:

```json
{
  "Version": "2012-10-17",
  "Statement": [
    { "Effect": "Allow", "Action": "ecr:GetAuthorizationToken", "Resource": "*" },
    {
      "Effect": "Allow",
      "Action": [
        "ecr:BatchCheckLayerAvailability", "ecr:InitiateLayerUpload", "ecr:UploadLayerPart",
        "ecr:CompleteLayerUpload", "ecr:PutImage", "ecr:BatchGetImage", "ecr:GetDownloadUrlForLayer"
      ],
      "Resource": "arn:aws:ecr:ap-south-1:<ACCOUNT_ID>:repository/luxeretail/*"
    },
    {
      "Effect": "Allow",
      "Action": [
        "ecs:DescribeTaskDefinition", "ecs:RegisterTaskDefinition",
        "ecs:UpdateService", "ecs:DescribeServices",
        "elasticloadbalancing:DescribeLoadBalancers"
      ],
      "Resource": "*"
    },
    {
      "Effect": "Allow",
      "Action": "iam:PassRole",
      "Resource": [
        "arn:aws:iam::<ACCOUNT_ID>:role/luxeretail-task-execution",
        "arn:aws:iam::<ACCOUNT_ID>:role/luxeretail-task"
      ],
      "Condition": { "StringEquals": { "iam:PassedToService": "ecs-tasks.amazonaws.com" } }
    }
  ]
}
```

Record the role ARN. 📸 Screenshot its Trust relationships tab.

---

## Part 5: Log groups

**CloudWatch → Log groups → Create**, five times:
`/aws/ecs/luxeretail/<service>`, retention **3 days** (saves cost).

---

## Part 6: ECS cluster on EC2

**ECS → Clusters → Create cluster**

| Setting | Value |
|---|---|
| Name | `luxeretail-cluster` |
| Infrastructure | **Amazon EC2 instances** only (untick Fargate) |
| Auto Scaling group | **Create new** |
| Provisioning model | On-demand |
| OS / architecture | **Amazon Linux 2023**, x86_64 |
| Instance type | **t3.small** |
| EC2 instance role | `luxeretail-ecs-instance` |
| Desired capacity | **min 0, max 4** |
| SSH key pair | optional |
| VPC / subnets | `luxeretail-vpc`, the **two public** subnets |
| Security group | `luxeretail-ecs-sg` |
| Auto-assign public IP | **Turn on** |
| Monitoring → Container Insights | on (useful charts; small CloudWatch cost) |

→ **Create**. The console builds the Auto Scaling group and a **capacity
provider** with managed scaling. ECS now starts and stops instances to fit the
tasks you ask for. With 0 tasks, it scales down to 0 instances.

**Service Connect namespace:** **Cloud Map → Create namespace**
- Name `luxeretail`, type **API calls** (HTTP namespace).
- Or create it in Part 8 on the first service.

---

## Part 7: Task definitions (five)

**ECS → Task definitions → Create new task definition** (use the form, not JSON).

| Service | Family | Container name | Container port | Port name |
|---|---|---|---|---|
| api-gateway | `luxeretail-api-gateway` | `api-gateway` | 8080 | `gateway-8080` |
| inventory-service | `luxeretail-inventory-service` | `inventory-service` | 8081 | `inventory-8081` |
| order-service | `luxeretail-order-service` | `order-service` | 8082 | `order-8082` |
| payment-service | `luxeretail-payment-service` | `payment-service` | 8083 | `payment-8083` |
| notification-service | `luxeretail-notification-service` | `notification-service` | 8084 | `notification-8084` |

For each one:

**Infrastructure requirements**
- Launch type: **Amazon EC2 instances** (untick Fargate)
- OS: Linux/X86_64
- Network mode: **bridge**
- Task size: **CPU 0.5 vCPU, memory 0.5 GB**. This fits 3 tasks per t3.small. The Dockerfiles cap the heap at 128 MB.
- Task role `luxeretail-task`, execution role `luxeretail-task-execution`

**Container**
- Image: `<ACCOUNT_ID>.dkr.ecr.ap-south-1.amazonaws.com/luxeretail/<service>:latest`
- Port mapping:
  - Container port from the table
  - Host port: **leave empty** (dynamic)
  - Protocol TCP
  - **Port name** from the table
  - **App protocol HTTP**
- Memory hard limit: 450 MiB

**Environment variables.** Service Connect names below match the discovery
names you set in Part 8.

*api-gateway:*

| Key | Value |
|---|---|
| `INVENTORY_URL` | `http://inventory-service:8081` |
| `ORDER_URL` | `http://order-service:8082` |
| `PAYMENT_URL` | `http://payment-service:8083` |
| `NOTIFICATION_URL` | `http://notification-service:8084` |

*order-service:* `INVENTORY_URL`, `PAYMENT_URL` and `NOTIFICATION_URL`, with the same values.

*inventory, order, payment, notification:*

| Key | Type | Value |
|---|---|---|
| `DB_URL` | Value | `jdbc:postgresql://<RDS_ENDPOINT>:5432/luxeretail?sslmode=require` |
| `DB_USER` | Value | `luxeadmin` |
| `DB_PASSWORD` | **ValueFrom** | `<RDS_SECRET_ARN>:password::` (or the Parameter Store ARN from Part 4.4, without the suffix) |

> If `DB_URL` is missing, the app quietly falls back to in-memory H2 and
> `/actuator/health` still says UP. Check the logs for `PostgreSQL`.

**Logging:** awslogs
- group `/aws/ecs/luxeretail/<service>`
- region `ap-south-1`
- stream prefix `ecs`

**Health check:**
- Command: `CMD-SHELL, wget -qO- http://localhost:<PORT>/actuator/health | grep -q UP || exit 1`
- Interval 30, timeout 5, retries 3, start period **120**

📸 Screenshot one finished task definition.

---

## Part 8: Load balancer

### 8.1 Target group
**EC2 → Target groups → Create**
- Target type: **Instances** (bridge mode registers instance + dynamic port)
- Name `luxeretail-gateway-tg`, protocol HTTP, port 8080, VPC `luxeretail-vpc`
- Health check path `/actuator/health`, healthy threshold 2, interval 15
- **Skip registering targets.** ECS does it.

**Attributes → Deregistration delay: 30 s**, so rolling deploys drain quickly.

### 8.2 ALB
**EC2 → Load balancers → Create → Application Load Balancer**
- Name **`luxeretail-alb`**, internet-facing, IPv4
- VPC `luxeretail-vpc`, both **public** subnets
- Security group `luxeretail-alb-sg` (remove default)
- Listener HTTP:80 → forward to `luxeretail-gateway-tg`

Record the **DNS name**.

> If the Free plan refuses the ALB, skip it. Give api-gateway a fixed host port
> 8080 in its task definition, allow 8080 from My IP on `luxeretail-ecs-sg`, and
> call `http://<instance-public-ip>:8080`. Mention it as a Free-plan limitation.

---

## Part 9: Push the first images

Services can't start until their images exist in ECR, so push them first.

**GitHub repo → Settings → Secrets and variables → Actions**

| Type | Name | Value |
|---|---|---|
| Secret | `AWS_DEPLOY_ROLE_ARN` | role ARN from 4.6 |
| Secret | `SONAR_TOKEN` | SonarCloud token (CI skips Sonar if unset) |
| Secret | `NVD_API_KEY` | free key from nvd.nist.gov (makes OWASP check fast) |
| Variable | `AWS_REGION` | `ap-south-1` |
| Variable | `ECS_CLUSTER` | `luxeretail-cluster` |
| Variable | `SONAR_ORGANIZATION` | your SonarCloud org key |

Then **Actions → Deploy → Run workflow** (branch main, service blank).

- The images build and push.
- Each job then fails at "Rolling deploy" because the services don't exist yet.
  **That's expected.**
- Check that ECR now has a `latest` tag and a SHA tag in all five repositories.

---

## Part 10: ECS services (five)

**ECS → luxeretail-cluster → Services → Create.** Create the four internal
services first and api-gateway last.

For each service:

| Setting | Value |
|---|---|
| Compute options | **Capacity provider strategy** → the cluster's default (the EC2 capacity provider) |
| Family / revision | `luxeretail-<service>` / LATEST |
| Service name | **`luxeretail-<service>`** |
| Desired tasks | **1** |
| Deployment | Rolling, min **100%**, max **200%**, ✅ circuit breaker + rollback |
| Placement | AZ balanced spread |
| **Service Connect** | ✅ Turn on, **Client and server**, namespace `luxeretail`, port alias = the port name, **discovery name and DNS = the service name** (for example `inventory-service`, port 8081) |
| Load balancing | none (api-gateway: see below) |

For **api-gateway** only:
- Service Connect: **Client side only** is enough.
- Load balancing: **Application Load Balancer → existing `luxeretail-alb`**.
- Container `api-gateway 8080`, existing listener **80**, existing target group **`luxeretail-gateway-tg`**.
- Health check grace period **120 s**.

Watch **Services → Tasks**. ECS adds instances through the capacity provider
(1–2 minutes), then tasks reach **RUNNING / HEALTHY** (2–3 minutes for the JVMs).

📸 Screenshot the cluster's Services tab (all 5 running) and Infrastructure tab (instances).

---

## Part 11: Test

```bash
ALB=http://<ALB-DNS>
curl -s $ALB/actuator/health
curl -s -X POST "$ALB/api/inventory" -H 'Content-Type: application/json' \
  -d '{"name":"Chrono Watch","price":1299.0,"stock":100}'
curl -s $ALB/api/inventory
curl -s -X POST "$ALB/api/orders" -H 'Content-Type: application/json' \
  -d '{"productId":1,"quantity":2}'
curl -s $ALB/api/payments
curl -s $ALB/api/notifications
```

📸 Screenshot each response and the target group's healthy targets.

**Proof that RDS is used, not H2:** CloudWatch → `/aws/ecs/luxeretail/inventory-service`
should show `HikariPool-1 - Added connection org.postgresql...`.

---

## Part 12: Autoscaling and scale to zero

**Per service: Update service → Service auto scaling**
- min 1, max 4
- Target tracking `ECSServiceAverageCPUUtilization` = 60, cooldowns 60 out / 300 in
- api-gateway also gets `ALBRequestCountPerTarget` = 200

Tasks scale on CPU and requests. The capacity provider then adds or removes
t3.small instances to fit them.

**Scale to zero.** Run in CloudShell (`>_` icon in the console):

```bash
for SVC in api-gateway inventory-service order-service payment-service notification-service; do
  aws ecs update-service --cluster luxeretail-cluster --service luxeretail-$SVC --desired-count 0
done
aws rds stop-db-instance --db-instance-identifier luxeretail-postgres
```

With no tasks, managed scaling takes the Auto Scaling group to **0 instances**,
so EC2 cost stops.

To bring it back:
- `aws rds start-db-instance ...`
- then `--desired-count 1` for each service. Do the internal services first.

For scheduled scaling (sale window up, off-peak down), use the
`put-scheduled-action` loop in `docs/aws-manual-setup.md` Part 10.2 and change
the region to ap-south-1.

> **Still costs money when idle:** the ALB, about $0.60 a day. Delete it if
> you won't demo for a while. A stopped RDS instance still bills for storage,
> and AWS restarts it after 7 days.

---

## Part 13: Continuous deployment from now on

- **Push to `main`** → CI runs (build, Sonar gate, OWASP, Trivy). Only if CI
  passes does **Deploy** run. Deploy builds, pushes, rescans, registers a new
  task definition revision and does a rolling update.
- **Zero downtime:**
  - Min healthy 100% keeps the old task serving until the new one passes the ALB health check.
  - The capacity provider adds an instance if there's no room for the extra task.
  - The circuit breaker rolls back a version that never becomes healthy.

> CI's OWASP step fails on CVSS ≥ 7, and its Trivy gate fails on HIGH. Both can
> block deploys on newly published CVEs. Fix by bumping `spring-boot-starter-parent`
> to the newest 3.5.x, or run **Deploy → Run workflow** manually for the demo.

📸 Screenshot a green CI run, a green Deploy run, and the ECS service's Deployments tab.

---

## Part 14: Teardown (after the assessment)

In this order:
1. ECS: set every service to 0, then **delete** each service, then **delete the cluster**. This removes the Auto Scaling group and the capacity provider.
2. EC2: delete the ALB, then the target group.
3. RDS: delete `luxeretail-postgres` (no final snapshot), then the subnet group and parameter group.
4. ECR: delete the five repositories.
5. Cloud Map: delete namespace `luxeretail`.
6. CloudWatch: delete the five log groups.
7. VPC: delete `luxeretail-vpc` (removes subnets, route tables, IGW, security groups, S3 endpoint).
8. IAM: delete the four roles and the OIDC provider. Secrets Manager: delete the RDS secret if it's still there.

Verify in CloudShell. Each command should print `[]`:

```bash
aws ecs list-clusters --query clusterArns
aws ec2 describe-instances --filters Name=instance-state-name,Values=running,stopped --query 'Reservations[].Instances[].InstanceId'
aws rds describe-db-instances --query 'DBInstances[].DBInstanceIdentifier'
aws elbv2 describe-load-balancers --query 'LoadBalancers[].LoadBalancerName'
aws ecr describe-repositories --query 'repositories[].repositoryName'
```

📸 Screenshot the output for the FinOps section.

---

## Troubleshooting

| Symptom | Cause / fix |
|---|---|
| Service stuck "0 running", event says *no container instance met all requirements* | Not enough memory or CPU. Raise Auto Scaling group max, or check the capacity provider is in the service's strategy. |
| `CannotPullContainerError` | Instance has no public IP (Part 6 auto-assign), image tag missing in ECR, or execution role missing |
| `ResourceInitializationError ... secrets` | Wrong secret ARN, missing `:password::`, or `read-db-secret` policy not on the execution role |
| Target group unhealthy | `luxeretail-ecs-sg` missing the 32768-65535 rule from the ALB SG, or grace period too short |
| Gateway 500 / `UnknownHostException inventory-service` | Service Connect not on for that service, or discovery name ≠ the hostname in the env var |
| DB connection refused / timeout | `luxeretail-rds-sg` must allow 5432 from `luxeretail-ecs-sg` |
| `no pg_hba.conf entry ... no encryption` | `sslmode=require` missing from `DB_URL` |
| Deploy fails "container not found" | Container name must equal the service name exactly |
| Free plan refuses a service | Use the fallback noted in that part, or upgrade to the Paid plan (unused credits still apply) |

---

## Values I created

| Item | Value |
|---|---|
| Account ID | |
| RDS endpoint | |
| RDS secret ARN | |
| ECR prefix | |
| Deploy role ARN | |
| ALB DNS name | |
| Security group IDs (alb / ecs / rds) | |
