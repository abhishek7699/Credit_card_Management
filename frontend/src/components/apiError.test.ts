import { expect, test } from 'vitest';
import { errorMessage, serverMessage } from './apiError';

test('serverMessage returns the message the server sent, exactly as sent', () => {
  expect(serverMessage({ status: 402, data: { error: 'Card could not be verified.' } })).toBe('Card could not be verified.');
});

test('serverMessage returns null when there is no message to show', () => {
  expect(serverMessage(undefined)).toBeNull();
  expect(serverMessage(null)).toBeNull();
  expect(serverMessage('boom')).toBeNull();
  expect(serverMessage({ status: 500 })).toBeNull();
  expect(serverMessage({ data: 'text' })).toBeNull();
  expect(serverMessage({ data: {} })).toBeNull();
  expect(serverMessage({ data: { error: '' } })).toBeNull();
  expect(serverMessage({ data: { error: 42 } })).toBeNull();
});

test('errorMessage capitalises the server message, and has a friendly 409 and a default', () => {
  expect(errorMessage({ data: { error: 'a stay can be at most 14 nights' } })).toBe('A stay can be at most 14 nights');
  expect(errorMessage({ status: 409 })).toBe('That room was just booked for those dates. Please choose another room.');
  expect(errorMessage({ status: 500 })).toBe('Something went wrong. Please try again.');
  expect(errorMessage(undefined)).toBe('Something went wrong. Please try again.');
});
