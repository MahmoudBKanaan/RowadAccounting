import test from 'node:test';
import assert from 'node:assert/strict';
import { currentMeasurement, operationsFresh, jobsCurrent, jobsTone, certificateTone }
  from '../src/features/operations/operationsPresentation.ts';

const now = Date.parse('2026-10-08T16:00:00Z');
const at = (delta = 0) => new Date(now + delta).toISOString();
const jobs = (extra = {}) => ({ availability: 'CURRENT', measuredAtUtc: at(), failed: 0,
  retrying: 0, queued: 0, running: 0, expiredLeases: 0, overdueDueWork: 0, ...extra });
const certificate = (extra = {}) => ({ availability: 'CURRENT', measuredAtUtc: at(), state: 'OK',
  serverNotAfterUtc: at(100 * 86400000), caNotAfterUtc: at(400 * 86400000), ...extra });

test('cached successful status becomes unusable on refresh failure or age beyond 15 seconds', () => {
  const status = { observedAtUtc: at() };
  assert.equal(operationsFresh(status, false, now, now), true);
  assert.equal(operationsFresh(status, true, now, now), false);
  assert.equal(operationsFresh(status, false, now, now + 15000), true);
  assert.equal(operationsFresh(status, false, now, now + 15001), false);
  for (const observedAtUtc of [null, 'invalid', at(-15001), at(120001)])
    assert.equal(operationsFresh({ observedAtUtc }, false, now, now), false);
  assert.equal(operationsFresh(undefined, false, now, now), false);
  assert.equal(operationsFresh(status, false, now + 120001, now), false);
});

test('missing, stale and malformed job probes never display healthy counts', () => {
  assert.equal(jobsCurrent(jobs(), now), true);
  for (const value of [undefined, jobs({ availability: 'UNAVAILABLE' }), jobs({ measuredAtUtc: at(-15001) }),
    jobs({ failed: null }), jobs({ running: -1 }), jobs({ queued: 1.5 }), jobs({ retrying: undefined })]) {
    assert.equal(jobsCurrent(value, now), false);
    assert.equal(jobsTone(value, true, now), 'warning');
  }
  assert.equal(jobsTone(jobs(), false, now), 'warning');
});

test('failed jobs, expired leases and delayed due work require attention', () => {
  for (const field of ['failed', 'expiredLeases', 'overdueDueWork'])
    assert.equal(jobsTone(jobs({ [field]: 1 }), true, now), 'danger');
  assert.equal(jobsTone(jobs({ retrying: 1 }), true, now), 'warning');
  for (const field of ['queued', 'running']) assert.equal(jobsTone(jobs({ [field]: 1 }), true, now), 'neutral');
  assert.equal(jobsTone(jobs(), true, now), 'positive');
});

test('certificate failures and stale or incomplete measurements cannot be green', () => {
  assert.equal(certificateTone(certificate(), now), 'positive');
  for (const state of ['EXPIRED', 'INVALID', 'NOT_YET_VALID'])
    assert.equal(certificateTone(certificate({ state }), now), 'danger');
  for (const value of [undefined, certificate({ state: 'MISSING' }), certificate({ state: 'RENEWAL_DUE' }),
    certificate({ availability: 'STALE' }), certificate({ measuredAtUtc: at(-3600001) }),
    certificate({ serverNotAfterUtc: null }), certificate({ serverNotAfterUtc: at(30 * 86400000) }),
    certificate({ caNotAfterUtc: at(90 * 86400000) })])
    assert.equal(certificateTone(value, now), 'warning');
});

test('measurement freshness rejects unknown availability and clocks more than two minutes ahead', () => {
  assert.equal(currentMeasurement('CURRENT', at(), now, 1000), true);
  for (const [availability, measured] of [['STALE', at()], ['UNAVAILABLE', at()], ['CURRENT', null],
    ['CURRENT', at(-1001)], ['CURRENT', at(120001)]])
    assert.equal(currentMeasurement(availability, measured, now, 1000), false);
});
