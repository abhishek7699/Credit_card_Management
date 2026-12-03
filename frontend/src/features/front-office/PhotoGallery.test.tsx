import { render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { expect, test } from 'vitest';
import { PhotoGallery } from './PhotoGallery';
import { makeRoom } from './testFixtures';

const photos = makeRoom().photos;

test('shows the first photo with its alt text and a position', () => {
  render(<PhotoGallery photos={photos} />);
  expect(screen.getByRole('img', { name: 'Room 101, queen bed' })).toBeInTheDocument();
  expect(screen.getByText(/Photo 1 of 3/)).toBeInTheDocument();
});

test('next and previous wrap around', async () => {
  render(<PhotoGallery photos={photos} />);
  await userEvent.click(screen.getByRole('button', { name: 'Next photo' }));
  expect(screen.getByText(/Photo 2 of 3/)).toBeInTheDocument();
  await userEvent.click(screen.getByRole('button', { name: 'Previous photo' }));
  await userEvent.click(screen.getByRole('button', { name: 'Previous photo' }));
  expect(screen.getByText(/Photo 3 of 3/)).toBeInTheDocument();
  await userEvent.click(screen.getByRole('button', { name: 'Next photo' }));
  expect(screen.getByText(/Photo 1 of 3/)).toBeInTheDocument();
});

test('thumbnails jump straight to a photo', async () => {
  render(<PhotoGallery photos={photos} />);
  await userEvent.click(screen.getByRole('button', { name: 'Show photo 3 of 3' }));
  expect(screen.getByText(/Photo 3 of 3/)).toBeInTheDocument();
  expect(screen.getByRole('button', { name: 'Show photo 3 of 3' })).toHaveAttribute('aria-current', 'true');
});

test('arrow keys move between photos', async () => {
  render(<PhotoGallery photos={photos} />);
  screen.getByRole('button', { name: 'Next photo' }).focus();
  await userEvent.keyboard('{ArrowRight}');
  expect(screen.getByText(/Photo 2 of 3/)).toBeInTheDocument();
  await userEvent.keyboard('{ArrowLeft}');
  expect(screen.getByText(/Photo 1 of 3/)).toBeInTheDocument();
  await userEvent.keyboard('a');
  expect(screen.getByText(/Photo 1 of 3/)).toBeInTheDocument();
});

test('a single photo has no controls, and no photos renders nothing', () => {
  const { container, rerender } = render(<PhotoGallery photos={photos.slice(0, 1)} />);
  expect(screen.queryByRole('button')).not.toBeInTheDocument();
  rerender(<PhotoGallery photos={[]} />);
  expect(container).toBeEmptyDOMElement();
});
