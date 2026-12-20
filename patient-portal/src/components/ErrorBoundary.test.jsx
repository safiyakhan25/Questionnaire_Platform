import { render, screen } from '@testing-library/react';
import { afterEach, it, expect, vi } from 'vitest';
import ErrorBoundary from './ErrorBoundary';

function Boom() {
  throw new Error('boom');
}

afterEach(() => {
  vi.restoreAllMocks();
});

it('renders a friendly fallback instead of a blank screen when a child throws', () => {
  vi.spyOn(console, 'error').mockImplementation(() => {});

  render(
    <ErrorBoundary>
      <Boom />
    </ErrorBoundary>,
  );

  expect(screen.getByText(/Something went wrong/)).toBeInTheDocument();
  expect(screen.getByRole('button', { name: 'Reload' })).toBeInTheDocument();
});

it('renders children normally when nothing throws', () => {
  render(
    <ErrorBoundary>
      <p>All good</p>
    </ErrorBoundary>,
  );

  expect(screen.getByText('All good')).toBeInTheDocument();
});
