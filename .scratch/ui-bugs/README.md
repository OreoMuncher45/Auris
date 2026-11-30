# UI bugs: rules for every fix

- **Mock-up first.** Show a current-vs-proposed mock-up and get approval before changing any code.
- **Base.** Your own branch from `origin/feature/automix-core-v2`. Never commit, push or merge into v2 itself, and don't push at all unless asked.
- **Performance is paramount.** Use the cheapest technique that gets the look; the mock-up gets a Performance section; measure before/after or label it "unmeasured"; fix perf problems found in passing in separate commits.
- **Don't change existing icons.** No swapping, redrawing, resizing, recolouring or replacing icon assets or vector drawables. (Ticket 02 may change the ink colour icons are tinted with, since that is the contrast fix.)
- **PRs.** Push the branch to `fork` (Vassista/Auris) and open the PR against OreoMuncher45/Auris with base `feature/automix-core-v2`. No Claude attribution and no personal data. Link and watch the PR. Fix or answer every CodeRabbit comment, resolve its thread via GraphQL, then post `@coderabbitai review`. Never merge; the maintainer merges.
- **Release.** Tickets 01, 02 and 04–09 ship in the private draft **Auris 3.2** (tag `v3.2`, versionCode 158), already built. 03 is dropped. Ticket 10 and later ship in **v4**, not 3.2: put their notes in `v4-ui-notes.md`, never in `v3.2-draft-notes.md`.
