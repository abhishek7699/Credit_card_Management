import { render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { expect, test, vi } from 'vitest';
import { RoomDetailDialog } from './RoomDetailDialog';
import { makeRoom } from './testFixtures';

function renderDialog(room = makeRoom({ breakfastIncluded: true })) {
  const onClose = vi.fn();
  const onBook = vi.fn();
  render(<RoomDetailDialog room={room} nights={2} onClose={onClose} onBook={onBook} />);
  return { onClose, onBook, room };
}

test('is a modal dialog with the room, its facts, floor, bathroom, amenities and price', () => {
  renderDialog();
  const dialog = screen.getByRole('dialog', { name: 'Room 101' });
  expect(dialog).toHaveAttribute('aria-modal', 'true');
  expect(dialog).toHaveTextContent('Floor 1');
  expect(dialog).toHaveTextContent('Private bathroom with shower');
  expect(dialog).toHaveTextContent('Breakfast included');
  expect(dialog).toHaveTextContent('$129.00 per night');
  expect(dialog).toHaveTextContent('Total for 2 nights: $258.00');
  expect(screen.getByRole('group', { name: 'Room photos' })).toBeInTheDocument();
});

test('focus starts on the close button and Escape closes it', async () => {
  const { onClose } = renderDialog();
  expect(screen.getByRole('button', { name: 'Close room details' })).toHaveFocus();
  await userEvent.keyboard('{Escape}');
  expect(onClose).toHaveBeenCalled();
});

test('Tab and Shift+Tab stay inside the dialog', async () => {
  renderDialog();
  const close = screen.getByRole('button', { name: 'Close room details' });
  const book = screen.getByRole('button', { name: 'Book this room' });
  book.focus();
  await userEvent.tab();
  expect(close).toHaveFocus();
  await userEvent.tab({ shift: true });
  expect(book).toHaveFocus();
  await userEvent.keyboard('{Enter}');
});

test('Book this room hands the room to the caller; the close button closes', async () => {
  const { onBook, onClose, room } = renderDialog();
  await userEvent.click(screen.getByRole('button', { name: 'Book this room' }));
  expect(onBook).toHaveBeenCalledWith(room);
  await userEvent.click(screen.getByRole('button', { name: 'Close room details' }));
  expect(onClose).toHaveBeenCalled();
});

test('locks page scroll while open, and gives focus back to the opener when it closes', () => {
  const opener = document.createElement('button');
  document.body.appendChild(opener);
  opener.focus();
  const { unmount } = render(<RoomDetailDialog room={makeRoom()} nights={2} onClose={vi.fn()} onBook={vi.fn()} />);
  expect(document.body.style.overflow).toBe('hidden');
  unmount();
  expect(document.body.style.overflow).toBe('');
  expect(opener).toHaveFocus();
  opener.remove();
});
