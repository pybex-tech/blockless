# Hosting

Each environment (staging, production) has its own Kubernetes cluster, databases and passwords.

| Part | Where |
|---|---|
| Services, ClamAV, Debezium | Amazon EKS, in "Auto Mode", where AWS manages the servers |
| Kafka, Redis, files | Amazon MSK, ElastiCache (Valkey, which is compatible with Redis), S3 |
| MongoDB | MongoDB Atlas, over a private connection |
| Passwords and keys | AWS Secrets Manager |
| Metrics and alerts | Prometheus and Grafana in the cluster. Alerts arrive by email |
| Logs | Amazon CloudWatch, kept for 30 days |

How a change goes live:

1. A pull request is checked by [CI](../.github/workflows/ci.yml).
2. After merging, CI builds the images, checks them for security holes and moves the `staging` branch. Argo CD, running in the staging cluster, sees that and installs it.
3. Someone starts the [Release to production](../.github/workflows/production.yml) workflow. It moves the `production` branch, and Argo CD in the production cluster does the same.

Never commit to the `staging` and `production` branches. They only point to commits of `main`.

| Folder | What it does |
|---|---|
| `terraform/shared` | Image storage, and GitHub's permission to publish. Once for all environments |
| `terraform/environment` | Everything one environment needs in AWS and Atlas |
| `helm/daily-updates` | Our services, network rules, connectors, alerts |
| `helm/platform` | What a new cluster needs first, and what Argo CD keeps installed |
| `environments` | How staging and production differ |
| `connect` | The Debezium image |

## What you need

- An AWS account and a MongoDB Atlas organisation, both with billing set up
- A domain name, whose DNS records you can change
- This folder as its own GitHub repository, with `main` as the default branch
- On your computer: `aws`, `terraform` 1.17 or newer, `kubectl`, `helm`, `jq` and `git`
- Accounts for SMS (MSG91), push (Firebase), maps (Google) and, if you want leave from Microsoft 365, an app registration at Microsoft. See "Settings for a real environment" in the [main README](../README.md). **Start MSG91 early**, because registering SMS templates in India takes time and nobody can sign in without it

**Cost.** These run all the time, also when nobody uses the app. As a rough guess, expect about US$400 a month for staging and US$1,300 or more for production. Check with the [AWS](https://calculator.aws/) and [Atlas](https://www.mongodb.com/pricing) calculators first. The database, Kafka and the outgoing internet connections (NAT gateways) cost the most.

## 1. Once for the whole project

Sign in with `aws sso login` or `aws configure`, then make a bucket where Terraform keeps its records. They contain passwords, so only give people access who may see those.

```bash
export AWS_REGION=ap-south-1
STATE=daily-updates-terraform-$(aws sts get-caller-identity --query Account --output text)
aws s3api create-bucket --bucket $STATE --create-bucket-configuration LocationConstraint=$AWS_REGION
aws s3api put-bucket-versioning --bucket $STATE --versioning-configuration Status=Enabled

cd deploy/terraform/shared
terraform init -backend-config="bucket=$STATE" -backend-config="region=$AWS_REGION"
terraform apply -var github_repository=OWNER/daily-updates-backend
```

In GitHub:

1. Under **Settings > Secrets and variables > Actions > Variables**, add the three values that Terraform printed. Until then, CI checks everything but publishes nothing.
2. Under **Settings > Environments**, make one named `production` and add the people who may approve a release.
3. Protect `main`, so that changes need a pull request and a passing CI.

Now run CI on `main`. It publishes the first images and creates the `staging` branch.

## 2. For each environment

Do this for staging first. For production, replace `staging` with `production` everywhere, and first run the **Release to production** workflow, so that its branch exists.

**Create it.** Fill in your own values in `terraform/environment/staging.tfvars`. In Atlas, create a service account with the *Organization Project Creator* role.

```bash
export MONGODB_ATLAS_CLIENT_ID=... MONGODB_ATLAS_CLIENT_SECRET=...
cd deploy/terraform/environment
terraform init -reconfigure -backend-config="bucket=$STATE" -backend-config="region=$AWS_REGION" -backend-config="key=staging.tfstate"
terraform apply -var-file=staging.tfvars
```

Read the plan before you type `yes`. Kafka alone takes about half an hour.

**Prove the domain is yours.** Add the DNS record from `terraform output certificate_dns_record`, and keep it there: AWS checks it again every year. Also click the link in the email that AWS sent to `alert_email`, or no alert will arrive.

**Fill in the outside services.** In AWS Secrets Manager, open `daily-updates/staging/outside-services`, choose *Retrieve secret value* and *Edit*, and fill in every value. Only the three `MICROSOFT_...` values may stay empty, which leaves Microsoft 365 off. `FIREBASE_CREDENTIALS_JSON` is the whole content of the file from Firebase. The three `FIRST_...` values create the first admin. A service won't start while one of its values is missing, and says which one in its log.

**Install.** For a private repository, first make a read-only key and add `argocd.pub` in GitHub under **Settings > Deploy keys**:

```bash
ssh-keygen -t ed25519 -N '' -f argocd
export GIT_REPOSITORY=git@github.com:OWNER/daily-updates-backend.git GIT_DEPLOY_KEY=$PWD/argocd
deploy/bootstrap.sh staging     # then delete the argocd key file
```

**Point the domain at it.** After about 15 minutes, this shows the load balancer's address. Add it as a CNAME record for your `api_host`.

```bash
aws eks update-kubeconfig --name daily-updates-staging
kubectl get ingress -n daily-updates
```

**Check it.** `curl -i https://YOUR_API_HOST/v1/projects` should answer 401. Then add managers as described in the [main README](../README.md).

## Everyday work

| To | Do this |
|---|---|
| See what Argo CD is doing | `kubectl get applications -n argocd`, or its web page: `kubectl port-forward -n argocd svc/argocd-server 8443:443`. The user is `admin`, and the password is in the secret `argocd-initial-admin-secret` |
| See graphs | `kubectl port-forward -n monitoring svc/monitoring-grafana 3000:80`. The password is in the secret `monitoring-grafana` |
| Read logs | CloudWatch, in the log group `/aws/containerinsights/daily-updates-staging/application` |
| Go back to an earlier version | Run **Release to production** with the earlier commit ID. For staging, revert on `main` |
| Renew Microsoft's client secret | Before it expires, make a new one in Microsoft Entra, then change `MICROSOFT_CLIENT_SECRET` as below for `calendar-service` |
| Change a secret | Edit it in Secrets Manager, wait 5 minutes, then `kubectl rollout restart deployment/<service> -n daily-updates` |
| Change sizes | The `.tfvars` file for databases, `deploy/environments` for the services |
| Check these files | `scripts/check-deploy.sh` |

The Terraform records hold the only other copy of the keys that protect phone numbers (`IDENTITY_ENCRYPTION_KEY`, `PEOPLE_ENCRYPTION_KEY`). Never replace those keys: numbers already saved could no longer be read.

If GitHub refuses to move a branch because "workflows" permission is missing, move it yourself: `git push --force origin <commit>:refs/heads/staging`.

## When an alert arrives

The email says what to do first. More on two of them:

**An event wasn't processed.** Find the error in the service's log around that time. After fixing the cause, the event can be read from its topic, named after the service, for example `work.people.person.v1.dlt`. There is no button yet to send it again.

**The outbox stopped.** `kubectl logs -n daily-updates deployment/outbox-connect` shows why. To start the connectors again: `kubectl rollout restart deployment/outbox-connect -n daily-updates`. Events are safe for about 72 hours.

## Remove an environment

The files, the database and the keys are protected against deletion on purpose. To remove them as well, first delete the `prevent_destroy` lines, and in production also set `termination_protection_enabled` to `false` and apply that.

```bash
kubectl delete application platform daily-updates monitoring external-secrets -n argocd
kubectl delete ingress api -n daily-updates                 # removes the load balancer
kubectl delete pvc --all -n monitoring                      # removes the disks
terraform destroy -var-file=staging.tfvars
```
