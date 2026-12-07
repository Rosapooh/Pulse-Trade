import { render, screen, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { describe, expect, it, vi } from 'vitest';
import { order } from '../test/fakes';
import { MyOrders } from './MyOrders';

const orders = [
  order({ orderId: 3, status: 'PARTIALLY_FILLED', filledQuantity: '0.4', averagePrice: '50000' }),
  order({ orderId: 2, status: 'FILLED', filledQuantity: '1' }),
  order({ orderId: 1, status: 'NEW', side: 'SELL', type: 'MARKET', price: null }),
];

describe('MyOrders', () => {
  it('shows open orders by default and everything under All', async () => {
    render(<MyOrders orders={orders} error={null} onCancel={vi.fn()} />);

    expect(screen.getByRole('tab', { name: 'Open (2)' })).toHaveAttribute('aria-selected', 'true');
    expect(screen.getByLabelText('Order 3')).toBeInTheDocument();
    expect(screen.getByLabelText('Order 1')).toBeInTheDocument();
    expect(screen.queryByLabelText('Order 2')).not.toBeInTheDocument();

    await userEvent.click(screen.getByRole('tab', { name: 'All' }));
    expect(screen.getByLabelText('Order 2')).toBeInTheDocument();
    expect(within(screen.getByLabelText('Order 2')).queryByRole('button')).not.toBeInTheDocument(); // closed: no cancel
  });

  it('renders fills, average price and market orders readably', () => {
    render(<MyOrders orders={orders} error={null} onCancel={vi.fn()} />);

    const partial = within(screen.getByLabelText('Order 3'));
    expect(partial.getByText('Partially filled')).toBeInTheDocument();
    expect(partial.getByText('0.4')).toBeInTheDocument();
    expect(within(screen.getByLabelText('Order 1')).getAllByText('Market')).toHaveLength(2); // type and price columns
  });

  it('cancels an order and disables the button while in flight', async () => {
    let finish!: () => void;
    const onCancel = vi.fn().mockReturnValue(new Promise<void>((r) => { finish = r; }));
    render(<MyOrders orders={orders} error={null} onCancel={onCancel} />);

    await userEvent.click(screen.getByRole('button', { name: 'Cancel order 3' }));

    expect(onCancel).toHaveBeenCalledWith(3);
    expect(screen.getByRole('button', { name: 'Cancel order 3' })).toBeDisabled();
    finish();
    expect(await screen.findByRole('button', { name: 'Cancel order 3' })).toBeEnabled();
  });

  it('shows errors and an empty state', () => {
    render(<MyOrders orders={[]} error="Order 9 cannot be cancelled: it is FILLED" onCancel={vi.fn()} />);

    expect(screen.getByRole('alert')).toHaveTextContent('cannot be cancelled');
    expect(screen.getByText('No open orders')).toBeInTheDocument();
  });
});
