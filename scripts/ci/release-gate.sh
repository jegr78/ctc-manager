#!/usr/bin/env bash
# Decides whether the checked revision SHA may be released and writes decision=release|skip.
# REQUIRED_JOBS lists "<workflow path>:<job name>" lines. Release needs, for each listed workflow,
# its latest push run on SHA to have succeeded with every listed job, and SHA to be the tip of
# origin/master apart from release and snapshot commits of an earlier attempt. Workflow runs are
# read instead of check runs because any workflow token with checks: write can forge a check run.
# A check that is still running, failed, was cancelled or is missing, and a revision that master
# has moved past, are skips; a later run releases the newer revision. Any API or git failure
# fails the script.
# TRIGGER_RUN_ID and TRIGGER_RUN_ATTEMPT name the completed run that started this gate. GitHub's API
# can lag behind it, and no later run would release the revision, so the gate reads again until the
# answers agree and fails when they do not. TRIGGER_* is empty in a manual run.
set -euo pipefail
shopt -s inherit_errexit

: "${OWNER_REPO:?}" "${SHA:?}" "${REQUIRED_JOBS:?}"
OUTPUT="${GITHUB_OUTPUT:-/dev/stdout}"
UNSETTLED_READS="${UNSETTLED_READS:-20}"
UNSETTLED_WAIT="${UNSETTLED_WAIT:-15}"
export REQUIRED_JOBS

decide() {
  echo "decision=$1" >> "${OUTPUT}"
  if [ "$1" = "skip" ]; then
    echo "::notice::Release skipped for ${SHA}: $2"
  else
    echo "Releasing ${SHA}: $2"
  fi
  exit 0
}

git cat-file -e "${SHA}^{commit}"
tip=$(git rev-parse origin/master)
if ! git merge-base --is-ancestor "${SHA}" "${tip}"; then
  decide skip "it is not on master"
fi
subjects=$(git log --format=%s "${SHA}..${tip}")
foreign=$(printf '%s\n' "${subjects}" \
  | grep -vE '^$|^release: v[0-9]+\.[0-9]+\.[0-9]+$|^chore: bump version to [0-9]+\.[0-9]+\.[0-9]+-SNAPSHOT \[skip ci\]$' || true)
if [ -n "${foreign}" ]; then
  decide skip "master has moved on to ${tip}"
fi

# Prints "<workflow or job>=<state>" for everything required. "unsettled" marks an answer that contradicts
# what is known: the triggering attempt is completed, and a completed run has no unfinished job.
read_states() {
  local runs latest jobs path run_id state
  runs=$(gh api --method GET "repos/${OWNER_REPO}/actions/runs" -f head_sha="${SHA}" -f event=push \
    -f branch=master -f per_page=100 --paginate --slurp)
  latest=$(printf '%s' "${runs}" | perl -MJSON::PP -0777 -ne '
    my ($trigger, $attempt) = ($ENV{TRIGGER_RUN_ID} || 0, $ENV{TRIGGER_RUN_ATTEMPT} || 1);
    my (%latest, $listed);
    for my $page (@{ JSON::PP->new->decode($_) }) {
      for my $run (@{ $page->{workflow_runs} }) {
        $listed = 1 if $run->{id} == $trigger;
        my $current = $latest{ $run->{path} };
        $latest{ $run->{path} } = $run if !$current || $run->{id} > $current->{id};
      }
    }
    print "run $trigger=0=unsettled\n" if $trigger && !$listed;
    my %seen;
    for my $line (split /\n/, $ENV{REQUIRED_JOBS}) {
      next if $line eq "";
      my ($path) = split /:/, $line, 2;
      next if $seen{$path}++;
      my $run = $latest{$path};
      my $read = $run ? $run->{run_attempt} // 1 : 0;
      my $state = !$run ? "missing"
        : $run->{id} == $trigger && ($read < $attempt || $read == $attempt && $run->{status} ne "completed") ? "unsettled"
        : $run->{status} ne "completed" ? "pending"
        : $run->{conclusion} // "unsettled";
      print "$path=", ($run ? $run->{id} : 0), "=$state\n";
    }')
  while IFS='=' read -r path run_id state; do
    if [ "${state}" != "success" ]; then
      printf '%s=%s\n' "${path}" "${state}"
      continue
    fi
    jobs=$(gh api --method GET "repos/${OWNER_REPO}/actions/runs/${run_id}/jobs" -f filter=latest -f per_page=100 \
      --paginate --slurp)
    printf '%s' "${jobs}" | WORKFLOW="${path}" perl -MJSON::PP -0777 -ne '
      my %jobs;
      for my $page (@{ JSON::PP->new->decode($_) }) {
        $jobs{ $_->{name} } = $_ for @{ $page->{jobs} };
      }
      for my $line (split /\n/, $ENV{REQUIRED_JOBS}) {
        my ($path, $name) = split /:/, $line, 2;
        next if !defined $name || $path ne $ENV{WORKFLOW};
        my $job = $jobs{$name};
        my $state = !$job ? "missing"
          : $job->{status} ne "completed" ? "unsettled"
          : $job->{conclusion} // "unsettled";
        print "$name=$state\n";
      }'
  done <<< "${latest}"
}

for ((read = 1; ; read++)); do
  states=$(read_states)
  unsettled=$(printf '%s' "${states}" | grep '=unsettled$' || true)
  [ -n "${unsettled}" ] || break
  if [ "${read}" -ge "${UNSETTLED_READS}" ]; then
    echo "::error::GitHub still reports finished work as unfinished: $(printf '%s' "${unsettled}" | paste -sd ' ' -). Start the release by hand."
    exit 1
  fi
  sleep "${UNSETTLED_WAIT}"
done

not_ready=$(printf '%s' "${states}" | grep -vE '^$|=success$' || true)
if [ -n "${not_ready}" ]; then
  decide skip "required checks not successful: $(printf '%s' "${not_ready}" | paste -sd ' ' -)"
fi
decide release "all required checks succeeded"
