# Releasing @imatefx/health-mcp-relay-core

Releases are published to npm by the
[`release-relay-core.yml`](../../.github/workflows/release-relay-core.yml) workflow
when a tag named `relay-core-vX.Y.Z` is pushed. The workflow:

1. installs the workspace with `pnpm install --frozen-lockfile` (Node 22, pnpm from `packageManager`),
2. checks that the tag version equals `version` in `packages/relay-core/package.json`, and fails if they differ,
3. builds, typechecks and tests relay-core,
4. packs it with `pnpm pack`, and fails if the packed `package.json` still contains a `workspace:` range,
5. in a separate `publish` job that runs in the `npm` GitHub environment and is the only job with `id-token: write`, upgrades npm to a pinned 11.x and runs `npm publish <tarball> --provenance --access public`.

Versions with a prerelease suffix (for example `0.3.0-rc.1`) are published under the
`next` dist-tag. All other versions are published under `latest`.

## Cutting a release

```sh
# 1. Bump the version (no git tag from npm; we use our own tag prefix)
cd packages/relay-core
npm version 0.3.0 --no-git-tag-version
cd ../..
git commit -am "relay-core 0.3.0"
git push origin main

# 2. Tag and push. The tag must be relay-core-v + the exact package.json version.
git tag relay-core-v0.3.0
git push origin relay-core-v0.3.0
```

Then approve the `npm` environment deployment in the Actions tab if the environment
has required reviewers.

### Dry run

Go to Actions, open **Release relay-core**, and choose **Run workflow** with
**Dry run** ticked (the default). It builds, tests and packs, then runs
`npm publish --dry-run`. The publish job is skipped and nothing reaches npm. A dry
run works from any branch.

A manual run with **Dry run** unticked publishes for real, but only when it is
started on a `relay-core-v*` tag (pick the tag under "Use workflow from"). From a
branch it fails before publishing.

## Authentication: trusted publishing first, token as fallback

| | Trusted publishing (OIDC), recommended | `NPM_TOKEN` secret, fallback |
|---|---|---|
| Secret stored in GitHub | none | granular npm access token |
| How the workflow uses it | npm CLI 11.5.1 or later detects GitHub OIDC and swaps it for a short-lived publish token | `NODE_AUTH_TOKEN: ${{ secrets.NPM_TOKEN }}` read by the `.npmrc` that `setup-node` writes |
| Provenance | automatic (public repo, public package) | `--provenance`, using the job's `id-token: write` |
| Works for the very first publish | not necessarily (see below) | yes |

The publish step sets both. The npm CLI tries OIDC first and only falls back to the
token when no trusted publisher matches. Use trusted publishing for normal releases.
Keep `NPM_TOKEN` only while bootstrapping, or as an emergency fallback, and delete it
once trusted publishing works.

Requirements for trusted publishing (npm docs, "Trusted publishing for npm packages"):

- npm CLI **11.5.1 or later** and Node **22.14.0 or later**. Node 22 bundles npm 10, so the workflow installs a pinned npm 11 (`NPM_VERSION` in the workflow).
- **GitHub-hosted runners only.** Self-hosted runners are not supported.
- The workflow needs `permissions: id-token: write`. Only the `publish` job has it.
- The trusted publisher entry must name the workflow **filename** exactly (`release-relay-core.yml`) and, because the job uses one, the environment `npm`.
- Provenance is only generated when the **repository is public** and the package is public.

## One-time setup

### 1. npm account and the `@imatefx` scope

The `@imatefx` scope belongs to the npm user or organization named `imatefx`. Either:

- publish as the npm **user** `imatefx` (the scope exists automatically), or
- create an npm **organization** `imatefx` at <https://www.npmjs.com/org/create> (the free plan is enough for public packages) and make the publishing account a member with publish rights.

Turn on 2FA for the account.

```sh
npm login             # opens the browser; log in as a user that can publish to @imatefx
npm whoami
npm org ls imatefx    # only if imatefx is an organization
```

### 2. First publish (manual)

The package does not exist on npm yet. Today a trusted publisher is configured from the
package's settings page (or `npm trust`), which needs the package to exist, so the first
version is published by hand. (If npm lets you set up a trusted publisher before the
first publish, you can skip this step and push the tag instead.)

From a clean checkout of the commit you are releasing:

```sh
pnpm install --frozen-lockfile
pnpm --filter @imatefx/health-mcp-relay-core build
pnpm --filter @imatefx/health-mcp-relay-core test
cd packages/relay-core
npm publish --dry-run --access public --provenance=false   # check the file list first
npm publish --access public --provenance=false             # asks for the 2FA code
```

`--provenance=false` is required locally because `package.json` sets
`publishConfig.provenance: true`, and provenance can only be generated in CI. This first
version therefore has no provenance attestation. All later CI releases have one.

Then tag that commit so the history matches the registry. Pushing this tag starts the
workflow, which fails at the publish step because the version already exists. That
failure is expected. To avoid it, set up step 3 first and bump the version for the
first CI release.

```sh
git tag relay-core-v0.2.0 && git push origin relay-core-v0.2.0
```

Alternative: create a granular access token (see step 5), store it as `NPM_TOKEN`, and
let the workflow do the first publish. That version then has provenance too. Delete
the token afterwards.

### 3. Configure the trusted publisher

On <https://www.npmjs.com/package/@imatefx/health-mcp-relay-core/access>, go to **Trusted
publishing**, choose **GitHub Actions**, and fill in:

| Field | Value |
|---|---|
| Organization or user | `imatefx` |
| Repository | `ai-health-mcp-relay` |
| Workflow filename | `release-relay-core.yml` |
| Environment name | `npm` |
| Allowed actions | tick **npm publish** (configurations created after 3 Sep 2026 allow only `npm stage publish` unless you tick it) |

Or use the CLI (npm 11.10 or later):

```sh
npm trust github @imatefx/health-mcp-relay-core \
  --repository imatefx/ai-health-mcp-relay \
  --file release-relay-core.yml \
  --environment npm \
  --allow-publish
npm trust list @imatefx/health-mcp-relay-core
```

A new trusted publisher configuration **expires if no publish succeeds through it
within 2 days**. Cut the next release soon after you create it. Entries cannot be
edited: to change the filename, repository or environment, delete the entry and
create it again. Renaming the workflow file breaks publishing until you do.

After the first OIDC release succeeds, harden the package: in **Settings → Publishing
access**, choose **Require two-factor authentication and disallow tokens**, then revoke
any automation tokens and delete the `NPM_TOKEN` secret. Trusted publishing still works
with tokens disallowed.

### 4. GitHub environment `npm`

In the repository, open **Settings → Environments → New environment** and name it `npm`.
Recommended settings:

- **Deployment branches and tags:** selected tags only, with the pattern `relay-core-v*`.
- **Required reviewers:** yourself, so every publish waits for approval.
- If you use the token fallback, add `NPM_TOKEN` as an **environment secret** here, not as a repository secret, so only the publish job can read it.

The workflow names this environment, so the first run creates it automatically if it
is missing, but without any protection rules.

### 5. (Fallback only) `NPM_TOKEN`

Create a **granular access token** at <https://www.npmjs.com/settings/~/tokens>:
read and write on `@imatefx/health-mcp-relay-core` only (or on the `@imatefx` scope for the very
first publish, before the package exists), with a short expiry. Save it as the `npm`
environment secret `NPM_TOKEN`. Granular write tokens bypass 2FA only if you allow
that when you create them. Delete the secret when trusted publishing is set up.

## Workspace protocol

relay-core has no `workspace:` dependencies (its dependencies and devDependencies are
all normal semver ranges), so its published `package.json`
is the same as the source. The workflow packs with `pnpm pack`, which would rewrite
`workspace:` ranges anyway, and fails the build if any remain in the tarball. It then
publishes that tarball with npm, so pnpm's protocol never reaches the registry.
`services/mcp-relay` depends on relay-core via `workspace:*`. It is not published, so
nothing changes for it.

## Troubleshooting

- **`Tag version 'X' does not match ... version 'Y'`**: the tag and `package.json` disagree. Delete the tag (`git push --delete origin relay-core-vX`), fix one of them, and tag again.
- **`ENEEDAUTH` / `E401` / `E404 Not Found - PUT`**: OIDC did not match a trusted publisher (check the workflow filename, the environment `npm`, and the repository owner and name) and no `NPM_TOKEN` was available.
- **`E422` provenance errors**: `repository.url` in `package.json` must point to `https://github.com/imatefx/ai-health-mcp-relay`, and the repository must be public.
- **`E403 cannot publish over the previously published version`**: bump the version. npm versions are immutable.
