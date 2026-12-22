# Model usage rule

Do not use `@preset/minimax-m4-review[1m]` (the Custom Fable model, selected
via the `fable` alias / `ANTHROPIC_DEFAULT_FABLE_MODEL`) unless the user
explicitly asks for it in the current request.

- Do not switch to `/model fable` on your own.
- Do not spawn subagents with that model on your own.
- If a task seems to need it, ask the user first.
