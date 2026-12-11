import { expect, test } from 'vitest';
import { fieldErrors } from './fieldErrors';

test('returns the per-field messages of a 400', () => {
  expect(fieldErrors({ status: 400, data: { govIdLast4: 'Must be exactly 4 letters or digits', firstName: 'must not be blank' } }))
    .toEqual({ govIdLast4: 'Must be exactly 4 letters or digits', firstName: 'must not be blank' });
});

test('ignores a whole-request {error} message, other statuses and anything malformed', () => {
  expect(fieldErrors({ status: 400, data: { error: 'a stay can be at most 14 nights' } })).toEqual({});
  expect(fieldErrors({ status: 409, data: { firstName: 'x' } })).toEqual({});
  expect(fieldErrors({ status: 400, data: { dateOfBirth: 42, lastName: '' } })).toEqual({});
  expect(fieldErrors({ status: 400, data: 'boom' })).toEqual({});
  expect(fieldErrors(null)).toEqual({});
  expect(fieldErrors('x')).toEqual({});
});
