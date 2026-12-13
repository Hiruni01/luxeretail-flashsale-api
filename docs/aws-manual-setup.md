# AWS Manual Setup Runbook

Click-by-click setup for the LuxeRetail flash-sale microservices on **ECS
Fargate**, configured entirely through the AWS Console (no IaC).

Work through the parts **in order** — each one depends on the previous.
Record every value in the "Values I created" table at the bottom as you go;
you will need them later.

> **Naming matters.** `.github/workflows/deploy.yml` looks resources up by
> name. Use the exact names given here or the pipeline will not find them.

**Region used throughout:** `eu-west-1` (Ireland). Pick one region and never
switch — resources in different regions cannot see each other.

---

## Part 0 — Before you start

- [ ] An AWS account with billing enabled
- [ ] Confirm the region selector (top right) says **Ireland / eu-west-1** on
      every single page. This is the most common cause of "resource not found".
- [ ] Set a billing alarm first (Part 11) if you are worried about cost

**Rough monthly cost if left running 24/7:** ALB ~$18, RDS `db.t4g.micro`
Single-AZ ~$13 (double for Multi-AZ), Fargate ~$30 for 8 small tasks, NAT $0
(not used). The scheduled scale-to-zero in Part 10 cuts the Fargate part to
near zero outside your demo windows.

---

## Part 1 — Network (VPC)

Console: **VPC → Create VPC**

- [ ] Select **VPC and more** (this wizard builds subnets and routing for you)
- [ ] Name tag auto-generation: `luxeretail`
- [ ] IPv4 CIDR: `10.20.0.0/16`
- [ ] IPv6: No
- [ ] Tenancy: Default
- [ ] **Number of Availability Zones: 2** ← required for the ALB
- [ ] Number of public subnets: **2**
- [ ] Number of private subnets: **2**
- [ ] **NAT gateways: None** ← saves ~$33/month per AZ
- [ ] **VPC endpoints: S3 Gateway** (free, speeds up image pulls)
- [ ] DNS hostnames: ✅ enabled, DNS resolution: ✅ enabled
- [ ] **Create VPC**

> **Why no NAT:** without it, Fargate tasks cannot reach ECR from a *private*
> subnet. So we run the tasks in the **public** subnets with a public IP, but
> their security group accepts no inbound traffic except from the ALB. The
> database stays in the private subnets. This is a documented cost/isolation
> trade-off — put it in your report under criterion 3.

### 1.1 Security groups

Console: **VPC → Security groups → Create security group**. Create three.

**`luxeretail-alb-sg`** — VPC: `luxeretail-vpc`
| Direction | Type | Source/Dest |
|---|---|---|
| Inbound | HTTP (80) | `0.0.0.0/0` |
| Inbound | HTTPS (443) | `0.0.0.0/0` |
| Outbound | All traffic | `0.0.0.0/0` |

**`luxeretail-tasks-sg`** — VPC: `luxeretail-vpc`
- [ ] Create it with **outbound All traffic → `0.0.0.0/0`** and no inbound yet
- [ ] Save it, then **edit inbound rules** and add:

| Type | Port | Source |
|---|---|---|
| Custom TCP | `8080` | `luxeretail-alb-sg` |
| Custom TCP | `8080-8090` | `luxeretail-tasks-sg` (itself) |

> The self-referencing rule is what lets order-service call inventory-service.
> You cannot add it during creation because the group does not exist yet.

**`luxeretail-rds-sg`** — VPC: `luxeretail-vpc`
| Type | Port | Source |
|---|---|---|
| Inbound: PostgreSQL | `5432` | `luxeretail-tasks-sg` |

---

## Part 2 — Database (RDS PostgreSQL)

Console: **RDS → Create database**

- [ ] **Standard create**
- [ ] Engine: **PostgreSQL**, version 16.x
- [ ] Templates: **Dev/Test** (or Free tier if you want zero cost — note Free
      tier forbids Multi-AZ, so mention that limitation in your report)
- [ ] Availability: **Multi-AZ DB instance** ← this is your RTO story
- [ ] DB instance identifier: `luxeretail-postgres`
- [ ] Master username: `luxeadmin`
- [ ] Credentials management: **Manage master credentials in AWS Secrets
      Manager** ← do this, it creates the Key Vault equivalent for you
- [ ] Encryption key: `aws/secretsmanager` (default) is fine
- [ ] Instance class: **db.t4g.micro**
- [ ] Storage: gp3, 20 GiB, **enable storage autoscaling**, max 100 GiB
- [ ] Connectivity: VPC `luxeretail-vpc`
- [ ] **Public access: No**
- [ ] VPC security group: **choose existing → `luxeretail-rds-sg`** (remove
      `default`)
- [ ] Database authentication: Password authentication
- [ ] Additional configuration → **Initial database name: `luxeretail`**
      ← easy to miss, and without it no database is created
- [ ] Backup retention: **7 days**, window 02:00–03:00 UTC
- [ ] ✅ Enable encryption at rest
- [ ] ✅ Enable Performance Insights
- [ ] ✅ Enable Enhanced Monitoring, 60s granularity
- [ ] Log exports: ✅ PostgreSQL log
- [ ] ✅ Enable deletion protection
- [ ] **Create database** (takes 10–15 minutes)

**Record afterwards:**
- [ ] Endpoint, e.g. `luxeretail-postgres.abc123.eu-west-1.rds.amazonaws.com`
- [ ] Secrets Manager secret ARN — find it on the database's
      **Configuration** tab under "Master credentials ARN"

### 2.1 Force TLS

Console: **RDS → Parameter groups → Create parameter group**
- [ ] Family `postgres16`, name `luxeretail-pg16`
- [ ] Edit → set `rds.force_ssl` = `1`
- [ ] Set `log_min_duration_statement` = `1000` (logs queries slower than 1s)
- [ ] Then **RDS → luxeretail-postgres → Modify → DB parameter group →
      `luxeretail-pg16`**, apply immediately, and reboot the instance

---

## Part 3 — Container registry (ECR)

Console: **ECR → Repositories → Create repository**. Repeat **five times**:

```
luxeretail/api-gateway
luxeretail/inventory-service
luxeretail/order-service
luxeretail/payment-service
luxeretail/notification-service
```

For each:
- [ ] Visibility: **Private**
- [ ] **Scan on push: ✅ enabled** ← third scanning layer, cite it in the report
- [ ] Encryption: AES-256 (or KMS)

Then cap storage cost on each repo:
- [ ] Repository → **Lifecycle policy → Create rule**
- [ ] Priority 1, "Any" tag status, **Image count more than 10**, action Expire

**Record:** your registry URI prefix,
`<account-id>.dkr.ecr.eu-west-1.amazonaws.com`

---

## Part 4 — IAM roles

### 4.1 Task execution role (used by the ECS agent)

Console: **IAM → Roles → Create role**
- [ ] Trusted entity: **AWS service** → Use case: **Elastic Container Service**
      → **Elastic Container Service Task**
- [ ] Attach policy: **AmazonECSTaskExecutionRolePolicy**
- [ ] Name: `luxeretail-task-execution`
- [ ] Create, then open the role → **Add permissions → Create inline policy**
      → JSON, name it `read-db-secret`:

```json
{
  "Version": "2012-10-17",
  "Statement": [
    {
      "Effect": "Allow",
      "Action": ["secretsmanager:GetSecretValue"],
      "Resource": ["PASTE_YOUR_RDS_SECRET_ARN_HERE"]
    },
    {
      "Effect": "Allow",
      "Action": ["kms:Decrypt"],
      "Resource": "*",
      "Condition": {
        "StringEquals": {
          "kms:ViaService": "secretsmanager.eu-west-1.amazonaws.com"
        }
      }
    }
  ]
}
```

### 4.2 Task role (used by the application itself)

- [ ] Same trusted entity (ECS Task), **no** managed policy
- [ ] Name: `luxeretail-task`
- [ ] Inline policy `telemetry`:

```json
{
  "Version": "2012-10-17",
  "Statement": [
    {
      "Effect": "Allow",
      "Action": [
        "ssmmessages:CreateControlChannel",
        "ssmmessages:CreateDataChannel",
        "ssmmessages:OpenControlChannel",
        "ssmmessages:OpenDataChannel"
      ],
      "Resource": "*"
    },
    {
      "Effect": "Allow",
      "Action": "cloudwatch:PutMetricData",
      "Resource": "*",
      "Condition": {
        "StringEquals": { "cloudwatch:namespace": "LuxeRetail/Application" }
      }
    }
  ]
}
```

> For the report: two roles, not one, is the least-privilege split AWS
> expects. The execution role can read the DB secret; the application role
> cannot. SQS permissions get added here later, and *only* to the services
> that need them.

### 4.3 GitHub OIDC provider

Console: **IAM → Identity providers → Add provider**
- [ ] Provider type: **OpenID Connect**
- [ ] Provider URL: `https://token.actions.githubusercontent.com`
- [ ] Click **Get thumbprint**
- [ ] Audience: `sts.amazonaws.com`
- [ ] **Add provider**

### 4.4 GitHub deploy role

Console: **IAM → Roles → Create role**
- [ ] Trusted entity: **Web identity**
- [ ] Identity provider: `token.actions.githubusercontent.com`
- [ ] Audience: `sts.amazonaws.com`
- [ ] GitHub organisation: `Hiruni01`, repository
      `luxeretail-flashsale-api`, branch `main`
- [ ] Name: `luxeretail-github-deploy`
- [ ] Create it, then **Trust relationships → Edit** and confirm the condition
      block reads exactly:

```json
"Condition": {
  "StringEquals": {
    "token.actions.githubusercontent.com:aud": "sts.amazonaws.com"
  },
  "StringLike": {
    "token.actions.githubusercontent.com:sub": "repo:Hiruni01/luxeretail-flashsale-api:ref:refs/heads/main"
  }
}
```

> **This condition is the whole security control.** Without the `sub`
> restriction, *any* GitHub repository on the internet could assume your role.

- [ ] Add inline policy `deploy` (replace `<ACCOUNT_ID>`):

```json
{
  "Version": "2012-10-17",
  "Statement": [
    {
      "Sid": "EcrAuth",
      "Effect": "Allow",
      "Action": "ecr:GetAuthorizationToken",
      "Resource": "*"
    },
    {
      "Sid": "EcrPush",
      "Effect": "Allow",
      "Action": [
        "ecr:BatchCheckLayerAvailability",
        "ecr:CompleteLayerUpload",
        "ecr:InitiateLayerUpload",
        "ecr:PutImage",
        "ecr:UploadLayerPart",
        "ecr:BatchGetImage",
        "ecr:GetDownloadUrlForLayer",
        "ecr:DescribeImages"
      ],
      "Resource": "arn:aws:ecr:eu-west-1:<ACCOUNT_ID>:repository/luxeretail/*"
    },
    {
      "Sid": "EcsDeploy",
      "Effect": "Allow",
      "Action": [
        "ecs:DescribeServices",
        "ecs:DescribeTaskDefinition",
        "ecs:DescribeTasks",
        "ecs:ListTasks",
        "ecs:RegisterTaskDefinition",
        "ecs:UpdateService"
      ],
      "Resource": "*"
    },
    {
      "Sid": "PassTaskRoles",
      "Effect": "Allow",
      "Action": "iam:PassRole",
      "Resource": [
        "arn:aws:iam::<ACCOUNT_ID>:role/luxeretail-task-execution",
        "arn:aws:iam::<ACCOUNT_ID>:role/luxeretail-task"
      ],
      "Condition": {
        "StringEquals": { "iam:PassedToService": "ecs-tasks.amazonaws.com" }
      }
    },
    {
      "Sid": "SmokeTest",
      "Effect": "Allow",
      "Action": "elasticloadbalancing:DescribeLoadBalancers",
      "Resource": "*"
    }
  ]
}
```

**Record:** the role ARN —
`arn:aws:iam::<ACCOUNT_ID>:role/luxeretail-github-deploy`

---

## Part 5 — Log groups

Console: **CloudWatch → Log groups → Create log group**. Five times:

```
/aws/ecs/luxeretail/api-gateway
/aws/ecs/luxeretail/inventory-service
/aws/ecs/luxeretail/order-service
/aws/ecs/luxeretail/payment-service
/aws/ecs/luxeretail/notification-service
```

- [ ] **Retention: 30 days** on each ← unbounded log retention is a classic
      runaway cost; mention this as a FinOps control

---

## Part 6 — Load balancer

Console: **EC2 → Target groups → Create target group** (do the target group
first, the ALB wizard asks for it)

- [ ] Target type: **IP addresses** ← mandatory for Fargate, not "Instances"
- [ ] Name: `luxeretail-gateway-tg`
- [ ] Protocol HTTP, port **8080**, VPC `luxeretail-vpc`
- [ ] Protocol version: HTTP1
- [ ] Health check path: **`/actuator/health`**
- [ ] Advanced health check settings:
      healthy threshold **2**, unhealthy **3**, timeout **5s**,
      interval **15s**, success codes **200**
- [ ] Attributes → **Deregistration delay: 30 seconds**
- [ ] Register targets: **skip this entirely** — ECS registers tasks for you
- [ ] Create

Console: **EC2 → Load Balancers → Create load balancer → Application Load
Balancer**
- [ ] Name: **`luxeretail-alb`** ← the smoke test looks for this exact name
- [ ] Scheme: Internet-facing, IP type IPv4
- [ ] VPC `luxeretail-vpc`, mappings: both AZs, **public** subnets
- [ ] Security group: `luxeretail-alb-sg` (remove `default`)
- [ ] Listener HTTP:80 → forward to `luxeretail-gateway-tg`
- [ ] Create

**Record:** the ALB DNS name — this is your public endpoint.

> The health check is what makes deploys zero-downtime: ECS only drains an old
> task once the replacement passes `/actuator/health`. Say that in your
> DevSecOps section.

---

## Part 7 — ECS cluster

Console: **ECS → Clusters → Create cluster**
- [ ] Name: `luxeretail-cluster`
- [ ] Infrastructure: **AWS Fargate (serverless)** ✅ only
- [ ] Monitoring: **✅ Use Container Insights** ← your Application Insights
      equivalent; needed for the task-count and JVM dashboards
- [ ] Create

---

## Part 8 — Task definitions (five)

Console: **ECS → Task definitions → Create new task definition**

Repeat for each service using this table:

| Service | Family | Container name | Port | CPU | Memory |
|---|---|---|---|---|---|
| api-gateway | `luxeretail-api-gateway` | `api-gateway` | 8080 | 0.5 vCPU | 1 GB |
| inventory-service | `luxeretail-inventory-service` | `inventory-service` | 8081 | 0.5 vCPU | 1 GB |
| order-service | `luxeretail-order-service` | `order-service` | 8082 | 0.5 vCPU | 1 GB |
| payment-service | `luxeretail-payment-service` | `payment-service` | 8083 | 0.5 vCPU | 1 GB |
| notification-service | `luxeretail-notification-service` | `notification-service` | 8084 | 0.25 vCPU | 0.5 GB |

> **The container name must match the table exactly.** `deploy.yml` passes
> `container-name: <service>` when it swaps the image in; a mismatch fails
> the deploy with "container not found".

For each task definition:
- [ ] Launch type: **AWS Fargate**, OS **Linux/X86_64**
- [ ] Task role: `luxeretail-task`
- [ ] Task execution role: `luxeretail-task-execution`
- [ ] Container image URI:
      `<ACCOUNT_ID>.dkr.ecr.eu-west-1.amazonaws.com/luxeretail/<service>:latest`
- [ ] Container port: from the table, TCP
- [ ] Essential container: ✅

**Environment variables** — add to every service:

| Key | Value |
|---|---|
| `JAVA_TOOL_OPTIONS` | `-XX:MaxRAMPercentage=75 -XX:InitialRAMPercentage=50` |
| `AWS_REGION` | `eu-west-1` |

Add to **api-gateway** only:

| Key | Value |
|---|---|
| `INVENTORY_URL` | `http://inventory-service.luxeretail.local:8081` |
| `ORDER_URL` | `http://order-service.luxeretail.local:8082` |
| `PAYMENT_URL` | `http://payment-service.luxeretail.local:8083` |
| `NOTIFICATION_URL` | `http://notification-service.luxeretail.local:8084` |

Add to **order-service** only:

| Key | Value |
|---|---|
| `INVENTORY_URL` | `http://inventory-service.luxeretail.local:8081` |
| `PAYMENT_URL` | `http://payment-service.luxeretail.local:8083` |
| `NOTIFICATION_URL` | `http://notification-service.luxeretail.local:8084` |

Add to **inventory, order, payment, notification** (the four with a database):

| Key | Value |
|---|---|
| `DB_URL` | `jdbc:postgresql://<RDS-ENDPOINT>:5432/luxeretail?sslmode=require` |
| `DB_USER` | `luxeadmin` |

**Secrets** (same four services) — in the container's *Environment variables*
section choose **ValueFrom** instead of Value:

| Key | ValueFrom |
|---|---|
| `DB_PASSWORD` | `<RDS_SECRET_ARN>:password::` |

> The trailing `:password::` extracts just that JSON key from the secret.
> Leaving it off injects the whole JSON blob and the app fails to connect.
> The password never appears in the task definition, the console, or git.

**Logging** — ✅ Use log collection, awslogs driver:
- [ ] `awslogs-group`: `/aws/ecs/luxeretail/<service>`
- [ ] `awslogs-region`: `eu-west-1`
- [ ] `awslogs-stream-prefix`: `ecs`

**Health check** (container-level, optional but good evidence):
- [ ] Command: `CMD-SHELL,wget -q -O - http://localhost:<PORT>/actuator/health | grep -q UP || exit 1`
- [ ] Interval 30, timeout 5, retries 3, **start period 90** (JVM warm-up)

> **Chicken-and-egg:** the `:latest` image does not exist in ECR yet, so the
> first service you create will fail to start. That is expected. Push images
> first (Part 12) or just let the first deploy fix it.

---

## Part 9 — ECS services (five)

**Create the internal services first, `api-gateway` last** — the gateway needs
the others' DNS names to resolve.

Console: **ECS → luxeretail-cluster → Services → Create**

For **inventory, payment, notification, order** (internal):
- [ ] Compute: **Launch type → FARGATE**, platform version LATEST
- [ ] Application type: **Service**
- [ ] Family: `luxeretail-<service>`, revision LATEST
- [ ] Service name: **`luxeretail-<service>`**
- [ ] Desired tasks: **2** (1 for notification-service)
- [ ] Deployment options → Min running tasks **100%**, Max **200%**
- [ ] ✅ **Use deployment circuit breaker** with ✅ **Rollback on failure**
- [ ] Networking: VPC `luxeretail-vpc`, **public** subnets (both),
      security group `luxeretail-tasks-sg`, **Public IP: Turned ON**
- [ ] Load balancing: **none**
- [ ] **Service discovery: ✅ Use service discovery**
  - First service only: **Create a new namespace** → `luxeretail.local`
  - Every service: **Create a new discovery service**, name = the service's
    short name (`inventory-service`, not `luxeretail-inventory-service`)
  - Record type **A**, TTL 10
- [ ] ✅ **Enable ECS Exec** (lets you shell into a task to debug)
- [ ] Create

For **api-gateway** (public) — same as above, except:
- [ ] Desired tasks: **2**
- [ ] Load balancing: ✅ **Use load balancing**, Application Load Balancer
- [ ] Choose **existing** load balancer `luxeretail-alb`
- [ ] Listener: use existing HTTP:80
- [ ] Target group: use existing **`luxeretail-gateway-tg`**
- [ ] Health check grace period: **120** seconds ← without this, ECS kills
      tasks before the JVM finishes starting, in an endless loop
- [ ] Service discovery: `api-gateway`

> **Public IP "Turned ON" is not optional** here. With no NAT gateway, a task
> without a public IP cannot pull its image from ECR and will fail with
> `CannotPullContainerError`. The security group still blocks all inbound
> traffic except from the ALB.

---

## Part 10 — Auto-scaling

### 10.1 Demand-based scaling

For **each** service: **ECS → service → Update service → Service auto scaling**
- [ ] ✅ Use service auto scaling
- [ ] Minimum tasks **2** (1 for notification), Maximum: 30 for inventory and
      order, 20 for gateway and payment, 10 for notification
- [ ] **Add policy → Target tracking**
  - Name `cpu-target`, metric **ECSServiceAverageCPUUtilization**,
    target **60**, scale-out cooldown **60**, scale-in cooldown **300**
- [ ] For **api-gateway**, add a second policy:
  - Name `request-target`, metric **ALBRequestCountPerTarget**,
    target **200**, cooldowns 60 / 300

> Asymmetric cooldowns are a deliberate choice: scale out in 60s, scale in
> after 300s. During a flash sale, briefly over-provisioning is far cheaper
> than dropping checkouts.

### 10.2 Scheduled scale-to-zero

The console has no UI for this, so use CloudShell (**the `>_` icon in the top
bar** — it is still "manual", just not clickable). Run for each service:

```bash
for SVC in api-gateway inventory-service order-service payment-service notification-service; do
  aws application-autoscaling put-scheduled-action \
    --service-namespace ecs \
    --resource-id "service/luxeretail-cluster/luxeretail-$SVC" \
    --scalable-dimension ecs:service:DesiredCount \
    --scheduled-action-name "${SVC}-offpeak-down" \
    --schedule "cron(0 1 * * ? *)" \
    --timezone UTC \
    --scalable-target-action MinCapacity=0,MaxCapacity=0

  aws application-autoscaling put-scheduled-action \
    --service-namespace ecs \
    --resource-id "service/luxeretail-cluster/luxeretail-$SVC" \
    --scalable-dimension ecs:service:DesiredCount \
    --scheduled-action-name "${SVC}-onpeak-up" \
    --schedule "cron(0 7 * * ? *)" \
    --timezone UTC \
    --scalable-target-action MinCapacity=1,MaxCapacity=20
done
```

Verify:
```bash
aws application-autoscaling describe-scheduled-actions --service-namespace ecs
```

> `MinCapacity=0` **and** `MaxCapacity=0` are both required. Setting only the
> minimum leaves target tracking free to scale straight back up.
>
> This is the direct answer to the case study's "scale down to zero off-peak":
> Fargate bills per second for running tasks, so zero tasks is a zero compute
> bill. An EC2 Auto Scaling Group cannot do this — its minimum instances keep
> billing. Use this comparison in deliverable 1.

---

## Part 11 — Cost control and monitoring

### 11.1 Activate cost allocation tags

Console: **Billing and Cost Management → Cost allocation tags**
- [ ] Find `Project` under user-defined tags → **Activate**
- [ ] Do the same for `Environment` and `Owner`

> Tags take up to 24 hours to appear in cost reports, and only apply from
> activation onward. Do this early.

Make sure your resources actually carry the tags — add
`Project=luxeretail`, `Environment=prod`, `Owner=<your-name>` to the cluster,
services, RDS instance and ALB.

### 11.2 Budget

Console: **Billing → Budgets → Create budget**
- [ ] Type **Cost budget**, name `luxeretail-monthly`
- [ ] Period Monthly, **Recurring**, Fixed amount **50 USD**
- [ ] Filter → **Tag** → `Project` = `luxeretail`
- [ ] Alert thresholds — add **four**:
      50% actual, 80% actual, 100% actual, **100% forecasted**
- [ ] Email recipient: your address

### 11.3 Alarms

Console: **CloudWatch → All alarms → Create alarm**. The ones worth having:

| Metric | Condition | Why |
|---|---|---|
| `AWS/ApplicationELB` → `TargetResponseTime` (p95) | > 2 for 3 datapoints | the case study's <2s SLO |
| `AWS/ApplicationELB` → `HTTPCode_Target_5XX_Count` | > 10 in 1 min | bad deploy |
| `AWS/ApplicationELB` → `HealthyHostCount` | < 1 | all gateway tasks down |
| `AWS/ECS` → `CPUUtilization` per service | > 85% for 3 min | at the scaling ceiling |
| `AWS/RDS` → `DatabaseConnections` | > 80 | pool exhaustion as tasks scale out |

- [ ] Create an SNS topic `luxeretail-alerts` when prompted, subscribe your
      email, and **click the confirmation link** — unconfirmed subscriptions
      silently drop alerts

### 11.4 Dashboard

Console: **CloudWatch → Dashboards → Create dashboard** → `luxeretail-flashsale`
- [ ] Line widget: ALB `TargetResponseTime` at p50/p95/p99, with a horizontal
      annotation at **2** — this one screenshot proves your SLO story
- [ ] Line widget: ALB `RequestCount` and `HTTPCode_Target_5XX_Count`
- [ ] Line widget: Container Insights `RunningTaskCount` for all five services
      — screenshot this across a scale-to-zero window as your evidence
- [ ] Line widget: RDS `CPUUtilization` and `DatabaseConnections`

---

## Part 12 — Wire up GitHub

Repo → **Settings → Secrets and variables → Actions**

**Variables** tab:
| Name | Value |
|---|---|
| `AWS_REGION` | `eu-west-1` |
| `ECS_CLUSTER` | `luxeretail-cluster` |
| `SONAR_ORGANIZATION` | your SonarCloud org key |

**Secrets** tab:
| Name | Value |
|---|---|
| `AWS_DEPLOY_ROLE_ARN` | `arn:aws:iam::<ACCOUNT_ID>:role/luxeretail-github-deploy` |
| `SONAR_TOKEN` | from SonarCloud → My Account → Security |
| `NVD_API_KEY` | free key from nvd.nist.gov (optional, makes OWASP ~10x faster) |

### 12.1 SonarCloud

- [ ] Sign in at sonarcloud.io with GitHub, import the repository
- [ ] Create **five** projects, keys `<org>_luxeretail-<service>`
      (this is the pattern `ci.yml` generates)
- [ ] Set each to **CI-based analysis**, not automatic
- [ ] Quality gate: the default **Sonar way** blocks on new bugs and
      vulnerabilities, which is what the rubric asks for. If the 80% coverage
      condition on new code blocks you, either write more tests or create a
      custom gate — and **say which you chose and why** in the report.

### 12.2 Branch protection

Repo → **Settings → Branches → Add branch protection rule**
- [ ] Branch name pattern: `main`
- [ ] ✅ Require a pull request before merging
- [ ] ✅ Require status checks to pass → search and select **`CI gate`**
- [ ] ✅ Require branches to be up to date before merging

> This is the bit that turns the YAML into an actual quality gate, and it is
> worth a screenshot: it proves code *cannot* reach `main`, and therefore
> cannot deploy, without passing Sonar, OWASP and Trivy.

### 12.3 First deploy

- [ ] Push to `main` (or Actions → Deploy → Run workflow)
- [ ] Watch CI go green, then Deploy
- [ ] `curl http://<ALB-DNS>/actuator/health` → `{"status":"UP"}`
- [ ] `curl http://<ALB-DNS>/api/inventory` → `[]`
- [ ] Create a product, then place an order end to end:

```bash
ALB=http://<your-alb-dns>
curl -X POST "$ALB/api/inventory" -H 'Content-Type: application/json' \
  -d '{"name":"Silk Scarf","price":129.99,"stock":100}'
curl -X POST "$ALB/api/orders" -H 'Content-Type: application/json' \
  -d '{"productId":1,"quantity":2}'
curl "$ALB/api/payments"
curl "$ALB/api/notifications"
```

---

## Troubleshooting

| Symptom | Cause |
|---|---|
| `CannotPullContainerError` | Task has no public IP, or no image pushed to ECR yet |
| Task starts then stops, no logs | Log group does not exist, or execution role lacks logs permission |
| `ResourceInitializationError: secrets` | Execution role missing `secretsmanager:GetSecretValue`, or wrong secret ARN |
| Target group stuck "unhealthy" | Grace period too short, wrong port, or `luxeretail-tasks-sg` missing the ALB inbound rule |
| App connects to H2 instead of RDS | `DB_URL` env var not set — the app silently falls back to in-memory H2 |
| `Connection refused` between services | Self-referencing rule missing on `luxeretail-tasks-sg` |
| DNS name does not resolve | Service discovery name has the `luxeretail-` prefix; it should be the short name |
| `Not authorized to perform sts:AssumeRoleWithWebIdentity` | The `sub` condition does not match your repo/branch exactly |
| OWASP job takes 20+ minutes | No `NVD_API_KEY` |

### Shut it all down after the demo

```bash
# Compute to zero (keeps everything configured for a re-demo)
for SVC in api-gateway inventory-service order-service payment-service notification-service; do
  aws ecs update-service --cluster luxeretail-cluster \
    --service "luxeretail-$SVC" --desired-count 0
done
```
Then, to stop the rest of the bill: delete the ALB, and either stop or delete
the RDS instance (deletion protection is on, so turn it off first).

---

## Values I created

| What | Value |
|---|---|
| AWS account ID | |
| Region | `eu-west-1` |
| VPC ID | |
| Public subnet IDs | |
| Private subnet IDs | |
| `luxeretail-alb-sg` ID | |
| `luxeretail-tasks-sg` ID | |
| `luxeretail-rds-sg` ID | |
| RDS endpoint | |
| RDS secret ARN | |
| ECR registry URI | |
| GitHub deploy role ARN | |
| ALB DNS name | |
| Target group ARN | |
