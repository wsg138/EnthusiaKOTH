# Legacy reward payout recovery

Applies to public winners when the match's frozen progression policy does not use progression claims. Private tests, no-winner results and progression payouts do not dispatch legacy rewards. A *win* is a game result, not evidence of payment. These records begin with this build; old logs and pre-upgrade wins do not become receipts.

- A unique match intent is saved to the plugin's SQLite database **before** reward protection reserves the win. If the journal cannot be opened, legacy payout fails closed; check the server log for the match ID.
- Chance draws, expanded commands, recipients and amounts are frozen together before any provider is called. A crash during planning leaves a visible match intent; it does not permit a second attempt or a fresh draw. A successful plan with no operations is valid (e.g. all chances missed).
- Each operation commits a reservation before the single Vault / guild bank / console dispatch. Other recipients can still be paid when one provider call throws or returns false. Operation ordering/duplicate command entries remain configured behavior, not deduplicated by payload.
- There is **no automatic or staff-command replay**. Provider acknowledgements and Minecraft command dispatch are not independent proof of an inventory or balance change. SQLite and the external providers do not share a transaction.

### Staff (`enthusiakoth.admin`)

1. Run `/ekoth payouts` for the oldest outstanding rows. If needed, continue with the cursor shown. Use `/ekoth payouts show <id>` for the exact match, arena, target and amount/command. Do not copy server-configured commands or recipient data to a public channel.
2. **PLANNING** = no complete plan; verify the protection audit and records before determining what, if anything, was owed. **PENDING** = frozen operation never reserved. **REVIEW** = reservation committed; effect unknown (including a crash before acknowledgement). **FAILED** = provider returned false; do not assume nothing was applied. **VERIFY_COMMAND** = Bukkit accepted a console command; its effect is unverified and remains outstanding until checked. **ACKNOWLEDGED** = a typed Vault/guild-bank provider returned success, not a balance readback. A match header marked **PLANNED** only means its operations were recorded.
3. Verify the external provider ledger, server logs, command-specific effects and recipient as appropriate. Never blindly rerun the command. If evidence is inconclusive, leave the row open. Where appropriate, handle any confirmed missing credit through the server's normal authorized manual process.
4. `/ekoth payouts resolve <id> confirmed <evidence>` records a verified settlement; `closed` records an investigated row where no further payout is due. Both retain the prior state, actor, timestamp and evidence; neither runs a command, deposits money, or resets eligibility.

### Verification

File-backed SQLite regressions cover operation failures, response loss, interrupted plan and acknowledgement writes, duplicate completion, ineligible/empty matches, stable pagination and reconciliation without redispatch. Native balances and inventories require a controlled server test with disposable recipients. The database and its write-ahead files (if used) must be backed up as a consistent unit; restoring an old snapshot can discard later receipts.
