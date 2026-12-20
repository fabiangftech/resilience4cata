#!/usr/bin/env bash
# Runs the HTTP load test on temporary EC2 machines: one cell per variant (a server running the service, a k6 load
# generator and a downstream stub, three on-demand machines of fixed types), in parallel, in as few batches as the
# account's On-Demand vCPU quota allows. Every resource is destroyed at the end, also on failure or Ctrl+C, and the
# script then checks with the AWS CLI that nothing tagged with the run is left.
#
#   infra/loadtest.sh [variant...]        (default: the 14 variants)
#   infra/loadtest.sh java-cata java-cata.2   (<variant>.<n>: the same variant again, in a cell of its own)
#
# Environment: RATE (default 2000 requests/s in the fixed stages), RAMP (default 3000,6000,9000,12000,15000,18000,
# 22000,26000, from a calibration run on 2026-12-18), SCALE (default 1: 10 minutes per cell), PHASES (empty: the
# full scenario; local,zero: the cheap-call phases one after the other, see loadtest.js), RATES (fixed rate per
# framework and phase, e.g. java=local:20000/zero:12000,spring=local:9000/zero:7000; others use RATE), MAX_CELLS (cap on the cells per batch), AWS_REGION (default
# us-east-1). Credentials: AWS_ACCESS_KEY_ID/AWS_SECRET_ACCESS_KEY or AWS_PROFILE; a .env at the repository root is
# loaded if present, or the file in ENV_FILE (AWS_ACCESS_KEY is accepted for the key id). Results: loadtest/build/aws/<run-id>/ (raw results
# per variant, summary.md, cleanup.txt).
set -euo pipefail

ROOT=$(cd "$(dirname "$0")/.." && pwd)
INFRA="$ROOT/infra/loadtest"
RATE=${RATE:-2000}
RAMP=${RAMP:-3000,6000,9000,12000,15000,18000,22000,26000}
SCALE=${SCALE:-1}
PHASES=${PHASES:-}
RATES=${RATES:-}  # per framework and phase, e.g. java=local:20000/zero:12000,spring=local:9000/zero:7000
RATES_JSON=$(python3 -c '
import json, sys
out = {}
for item in filter(None, sys.argv[1].split(",")):
    framework, phases = item.split("=")
    out[framework] = phases.replace("/", ",")
print(json.dumps(out, separators=(",", ":")))
' "$RATES")
VCPUS_PER_CELL=16  # c7g.xlarge (4) + c7g.2xlarge (8) + c7g.xlarge (4)
ALL=$(python3 "$INFRA/summary.py" --variants)
VARIANTS=${*:-$ALL}

ENV_FILE=${ENV_FILE:-$ROOT/.env}
if [ -f "$ENV_FILE" ]; then
  set -a; . "$ENV_FILE"; set +a
  export AWS_ACCESS_KEY_ID=${AWS_ACCESS_KEY_ID:-${AWS_ACCESS_KEY:-}}
fi
export AWS_REGION=${AWS_REGION:-us-east-1} AWS_DEFAULT_REGION=${AWS_REGION:-us-east-1}

RUN_ID=$(date +%Y%m%d-%H%M%S)
WORK="$ROOT/loadtest/build/aws/$RUN_ID"
mkdir -p "$WORK/results"
log() { echo "$(date +%H:%M:%S) $*" | tee -a "$WORK/run.log"; }

# 1. Build every application locally: the machines only need a JDK (and the load machine k6).
log "building the bundles"
(cd "$ROOT" && ./gradlew -q :loadtest:bundles)

# 2. Batches: the Running On-Demand Standard instances quota (vCPUs) minus what already runs.
quota=$(aws service-quotas get-service-quota --service-code ec2 --quota-code L-1216C47A --query 'Quota.Value' --output text)
used=$(aws ec2 describe-instances --filters Name=instance-state-name,Values=pending,running \
    --query 'Reservations[].Instances[?InstanceLifecycle==null].CpuOptions.[CoreCount,ThreadsPerCore]' --output text \
    | awk '{ n += $1 * $2 } END { print n + 0 }')
per_batch=$(( (${quota%.*} - used) / VCPUS_PER_CELL ))
[ -z "${MAX_CELLS:-}" ] || [ "$per_batch" -le "$MAX_CELLS" ] || per_batch=$MAX_CELLS
[ "$per_batch" -ge 1 ] || { echo "On-Demand vCPU quota $quota with $used in use: not one cell (16 vCPUs) fits" >&2; exit 1; }
read -r -a variants <<< "$(echo $VARIANTS)"
batches=$(( (${#variants[@]} + per_batch - 1) / per_batch ))
log "quota $quota vCPUs, $used in use: $per_batch cells per batch, ${#variants[@]} cells in $batches batches"
echo "quota=$quota used=$used per_batch=$per_batch batches=$batches rate=$RATE ramp=$RAMP scale=$SCALE phases=$PHASES rates=$RATES" > "$WORK/plan.txt"
git -C "$ROOT" rev-parse --short HEAD >> "$WORK/plan.txt"

TF=(terraform -chdir="$INFRA")
STRATEGY=cluster
tf() { # <apply|destroy>: with this run's variables and the current batch (CELLS_JSON)
  "${TF[@]}" "$1" -auto-approve -input=false -var "run_id=$RUN_ID" -var "region=$AWS_REGION" \
      -var "bundles_dir=$ROOT/loadtest/build/bundles" -var "rate=$RATE" -var "ramp=$RAMP" -var "scale=$SCALE" \
      -var "phases=$PHASES" -var "rates=$RATES_JSON" -var "placement_strategy=$STRATEGY" -var "cells=$CELLS_JSON"
}
CELLS_JSON='{}'
destroy() {
  log "destroying run $RUN_ID"
  local ok=
  for _ in 1 2 3; do
    tf destroy >> "$WORK/destroy.log" 2>&1 && { ok=1; break; }
    sleep 20
  done
  [ -n "$ok" ] && log "destroyed" || echo "terraform destroy FAILED: see $WORK/destroy.log" >&2
  verify
}
# Everything tagged with the run that still exists, from the AWS CLI rather than from Terraform's state.
verify() {
  {
    echo "Resources tagged Run=$RUN_ID after the destroy ($(date -u +%FT%TZ)):"
    echo "instances: $(aws ec2 describe-instances --filters Name=tag:Run,Values="$RUN_ID" \
        Name=instance-state-name,Values=pending,running,stopping,stopped,shutting-down \
        --query 'Reservations[].Instances[].InstanceId' --output text)"
    echo "placement groups: $(aws ec2 describe-placement-groups --filters Name=tag:Run,Values="$RUN_ID" \
        --query 'PlacementGroups[].GroupName' --output text)"
    echo "vpcs: $(aws ec2 describe-vpcs --filters Name=tag:Run,Values="$RUN_ID" --query 'Vpcs[].VpcId' --output text)"
    echo "security groups: $(aws ec2 describe-security-groups --filters Name=tag:Run,Values="$RUN_ID" \
        --query 'SecurityGroups[].GroupId' --output text)"
    echo "buckets: $(for b in $(aws s3api list-buckets --query 'Buckets[?starts_with(Name, `r4c-loadtest-`)].Name' --output text); do
        aws s3api get-bucket-tagging --bucket "$b" --query "TagSet[?Key=='Run' && Value=='$RUN_ID'].Value" --output text 2>/dev/null \
            | grep -q . && echo "$b"; done)"
    echo "roles: $(for r in $(aws iam list-roles --query 'Roles[?starts_with(RoleName, `r4c-loadtest-`)].RoleName' --output text); do
        aws iam list-role-tags --role-name "$r" --query "Tags[?Key=='Run' && Value=='$RUN_ID'].Value" --output text \
            | grep -q . && echo "$r"; done)"
    echo "instance profiles: $(for p in $(aws iam list-instance-profiles --query 'InstanceProfiles[?starts_with(InstanceProfileName, `r4c-loadtest-`)].InstanceProfileName' --output text); do
        aws iam list-instance-profile-tags --instance-profile-name "$p" --query "Tags[?Key=='Run' && Value=='$RUN_ID'].Value" --output text \
            | grep -q . && echo "$p"; done)"
  } | tee "$WORK/cleanup.txt"
}
trap destroy EXIT
# Ctrl+C or a kill ends the script through exit, so that the EXIT trap destroys everything.
trap "exit 130" INT TERM

"${TF[@]}" init -input=false > "$WORK/init.log"
BUCKET=
for ((b = 0; b < batches; b++)); do
  batch=("${variants[@]:$((b * per_batch)):$per_batch}")
  # Each cell's index fixes its addresses: a variant's place among all variants, a repeat's after them.
  CELLS_JSON=$(python3 -c '
import json, sys
names, cells, batch = sys.argv[1].split(), sys.argv[2].split(), sys.argv[3:]
repeats = [c for c in cells if c not in names]
assert all(r.split(".")[0] in names for r in repeats), repeats
print(json.dumps({c: names.index(c) if c in names else len(names) + repeats.index(c) for c in batch}, separators=(",", ":")))
' "$ALL" "${variants[*]}" "${batch[@]}")
  log "batch $((b + 1))/$batches: ${batch[*]} (placement: $STRATEGY)"
  # A cluster placement group can lack capacity: fall back to no group, and record it.
  for attempt in 1 2 3; do
    if tf apply >> "$WORK/apply.log" 2>&1; then break; fi
    if [ "$STRATEGY" = cluster ] && tail -50 "$WORK/apply.log" | grep -qE 'InsufficientInstanceCapacity|capacity'; then
      STRATEGY=none
      log "no capacity in the cluster placement group: falling back to no placement group"
    fi
    [ $attempt -lt 3 ] || { log "terraform apply failed 3 times (see apply.log): continuing with what started"; break; }
    sleep 15
  done
  echo "batch $((b + 1)): ${batch[*]} placement=$STRATEGY" >> "$WORK/plan.txt"
  BUCKET=$("${TF[@]}" output -raw bucket) || { echo "no bucket: nothing was created" >&2; exit 1; }
  # Wait for the three done markers of each cell (written on exit, also after a failure or the time limit).
  deadline=$(( $(date +%s) + 30 * 60 ))
  pending=" ${batch[*]} "
  while [ -n "${pending// /}" ] && [ "$(date +%s)" -lt "$deadline" ]; do
    sleep 30
    markers=$({ aws s3 ls --recursive "s3://$BUCKET/results/" || true; } | awk '{ print $4 }')
    for v in $pending; do
      if grep -qx "results/$v/load.done" <<< "$markers" && grep -qx "results/$v/server.done" <<< "$markers" \
          && grep -qx "results/$v/stub.done" <<< "$markers"; then
        log "$v finished"; pending=${pending/ $v / }
      fi
    done
  done
  [ -z "${pending// /}" ] || log "timed out waiting for:$pending"
  for v in "${batch[@]}"; do
    aws s3 cp --recursive --quiet "s3://$BUCKET/results/$v/" "$WORK/results/$v/" || log "no results for $v"
  done
done

# 3. Summarise; the trap destroys everything and checks what is left.
if [ -z "$PHASES" ]; then
  python3 "$INFRA/summary.py" "$WORK/results" > "$WORK/summary.md"
else
  # One summary per phase, over the cells' results/<cell>/<phase>/ directories.
  for phase in ${PHASES//,/ }; do
    mkdir -p "$WORK/$phase"
    for cell in "$WORK"/results/*/; do
      cell=$(basename "$cell")
      [ -d "$WORK/results/$cell/$phase" ] && ln -sfn "$WORK/results/$cell/$phase" "$WORK/$phase/$cell"
    done
    { echo "## Phase $phase"; echo; python3 "$INFRA/summary.py" "$WORK/$phase"; } >> "$WORK/summary.md"
  done
fi
cat "$WORK/summary.md"
log "results in $WORK"
