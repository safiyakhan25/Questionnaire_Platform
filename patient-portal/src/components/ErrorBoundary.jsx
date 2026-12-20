import { Component } from 'react';
import { Button } from './base/buttons/button';

// Standing gap closed: an uncaught render-time exception anywhere in the tree used to produce
// React's default blank/broken screen, not a friendly fallback. Class component because
// getDerivedStateFromError/componentDidCatch have no hook equivalent.
export default class ErrorBoundary extends Component {
  state = { hasError: false };

  static getDerivedStateFromError() {
    return { hasError: true };
  }

  componentDidCatch(error, info) {
    console.error('Unhandled UI error', error, info);
  }

  render() {
    if (this.state.hasError) {
      return (
        <div className="flex min-h-screen items-center justify-center p-4">
          <div className="w-full max-w-md rounded-2xl border border-secondary bg-primary p-8 text-center shadow-lg">
            <p className="mb-4 text-sm text-error-primary">Something went wrong. Please reload the page.</p>
            <Button type="button" color="primary" onClick={() => window.location.reload()}>
              Reload
            </Button>
          </div>
        </div>
      );
    }
    return this.props.children;
  }
}
