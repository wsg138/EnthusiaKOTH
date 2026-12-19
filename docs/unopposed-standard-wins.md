# Ordinary KOTH payouts

For future public matches, set the existing configuration key
`reward-protection.allow-unopposed-standard-wins` to true to allow a scoring
winner to receive ordinary round payouts without an independent opponent. This
setting applies to regular KOTH and Blitz rounds. It defaults to false and does
not replay past payouts.

The effective round policy is selected when the match starts. Account, roster,
minimum team count, and repeat opponent checks remain in effect. When a qualifying
independent rival was present, the ordinary repeat opponent limit still applies.

Keep `require-opposition` true for official Blitz Pioneer eligibility. An ordinary
win can pay and appear in win history while its Pioneer ledger row is void because
it lacked qualifying opposition. Rival-based cosmetic requirements also remain
independent from ordinary payout policy.
