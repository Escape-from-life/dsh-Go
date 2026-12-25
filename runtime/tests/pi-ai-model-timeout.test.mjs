// Model-level request timeouts: a slow local model can raise its own header
// timeout and stream idle watchdog without changing sibling models or the
// route defaults. Run with DSH_PREFIX pointing at the patched DSH prefix.
import assert from 'node:assert/strict';
import { join, resolve } from 'node:path';
import { pathToFileURL } from 'node:url';
import test from 'node:test';

if (!process.env.DSH_PREFIX) throw Error('DSH_PREFIX must select the locked actual package view');
const prefix = resolve(process.env.DSH_PREFIX);
const load = (name) => import(pathToFileURL(join(prefix, 'node_modules/@deepseek-ai', name, 'lib/index.js')));
const { Context } = await load('cordis');
const { LlmRuntime } = await load('dsh-llm');
const pi = await load('dsh-llm-pi-ai');

test('pi-ai resolves per-model timeoutMs and streamIdleTimeoutMs over route defaults', async (t) => {
  const ctx = new Context();
  t.after(() => ctx.fiber.dispose());
  await ctx.plugin(LlmRuntime).await();
  const route = 'local-slow-timeout-fixture';
  const mounted = ctx.plugin(pi, {
    providers: {
      [route]: {
        api: 'openai-completions',
        baseURL: 'http://127.0.0.1:1/v1',
        models: [
          { id: 'slow-model', timeoutMs: 1800000, streamIdleTimeoutMs: 1800000 },
          { id: 'fast-model' },
        ],
      },
    },
  });
  await mounted.await();
  const registration = ctx.llm.adapters.get(route);
  assert(registration, 'the configured route is registered');
  const profile = registration.adapter.current().profiles.get(route);
  assert(profile, 'the configured profile resolves');
  assert.deepEqual(profile.configuredModelTimeouts.get('slow-model'), {
    timeoutMs: 1800000,
    streamIdleTimeoutMs: 1800000,
  });
  assert.equal(profile.configuredModelTimeouts.get('fast-model'), undefined);
  assert.equal(profile.streamIdleTimeoutMs, 300000, 'the route keeps the engine default');
  assert.equal(profile.timeoutMs, undefined, 'the route keeps no header timeout override');
});
