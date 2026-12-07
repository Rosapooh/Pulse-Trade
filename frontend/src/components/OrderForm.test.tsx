import { screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { describe, expect, it, vi } from 'vitest';
import { ApiError } from '../api/client';
import { BTC, fakeApi, order, renderWithServices, trade } from '../test/fakes';
import { OrderForm } from './OrderForm';

const price = () => screen.getByRole('textbox', { name: /price/i });
const quantity = () => screen.getByRole('textbox', { name: /quantity/i });

describe('OrderForm', () => {
  it('places a valid limit order with decimal strings', async () => {
    const api = fakeApi({
      placeOrder: vi.fn().mockResolvedValue({ order: order({ orderId: 12, status: 'FILLED' }), trades: [trade(1, '50000', '0.5')] }),
    });
    const onPlaced = vi.fn();
    renderWithServices(<OrderForm instrument={BTC} onPlaced={onPlaced} />, { api, signedInAs: 'alice' });

    await userEvent.click(screen.getByRole('button', { name: 'Sell' }));
    await userEvent.type(price(), '50000.25');
    await userEvent.type(quantity(), '0.5');
    expect(screen.getByText('25000.125 USD')).toBeInTheDocument(); // estimated total
    await userEvent.click(screen.getByRole('button', { name: 'Sell BTC' }));

    expect(api.placeOrder).toHaveBeenCalledWith({
      symbol: 'BTC-USD', side: 'SELL', type: 'LIMIT', timeInForce: 'GTC', price: '50000.25', quantity: '0.5',
    });
    expect(await screen.findByRole('status')).toHaveTextContent('Order #12 filled · 1 trade');
    expect(onPlaced).toHaveBeenCalledWith(expect.objectContaining({ orderId: 12 }));
    expect(quantity()).toHaveValue(''); // ready for the next order
  });

  it('catches tick/lot mistakes before calling the server', async () => {
    const api = fakeApi();
    renderWithServices(<OrderForm instrument={BTC} />, { api, signedInAs: 'alice' });

    await userEvent.type(price(), '50000.001');
    await userEvent.type(quantity(), '0.00001');
    await userEvent.click(screen.getByRole('button', { name: 'Buy BTC' }));

    expect(screen.getByText('Must be a multiple of 0.01')).toBeInTheDocument();
    expect(screen.getByText('Must be a multiple of 0.0001')).toBeInTheDocument();
    expect(price()).toHaveAttribute('aria-invalid', 'true');
    expect(api.placeOrder).not.toHaveBeenCalled();

    // errors update live once the user starts fixing them
    await userEvent.clear(price());
    await userEvent.type(price(), '50000');
    expect(screen.queryByText('Must be a multiple of 0.01')).not.toBeInTheDocument();
  });

  it('market orders hide the price and only offer IOC/FOK', async () => {
    const api = fakeApi({ placeOrder: vi.fn().mockResolvedValue({ order: order({ orderId: 3, type: 'MARKET', price: null, status: 'CANCELLED' }), trades: [] }) });
    renderWithServices(<OrderForm instrument={BTC} />, { api, signedInAs: 'alice' });

    await userEvent.click(screen.getByRole('tab', { name: 'Market' }));

    expect(screen.queryByRole('textbox', { name: /price/i })).not.toBeInTheDocument();
    const tif = screen.getByRole('combobox', { name: 'Time in force' });
    expect([...tif.querySelectorAll('option')].map((o) => o.value)).toEqual(['IOC', 'FOK']);
    expect(tif).toHaveValue('IOC');

    await userEvent.type(quantity(), '1');
    await userEvent.click(screen.getByRole('button', { name: 'Buy BTC' }));
    expect(api.placeOrder).toHaveBeenCalledWith(expect.objectContaining({ type: 'MARKET', timeInForce: 'IOC', price: undefined }));
  });

  it('shows server field errors and the reason', async () => {
    const api = fakeApi({
      placeOrder: vi.fn().mockRejectedValue(new ApiError(422, 'Order rejected', 'Order breaches a risk limit', [
        { field: 'price', code: 'PRICE_OUTSIDE_BAND', message: 'Price is more than 10% away from the last trade price' },
      ])),
    });
    renderWithServices(<OrderForm instrument={BTC} />, { api, signedInAs: 'alice' });

    await userEvent.type(price(), '90000');
    await userEvent.type(quantity(), '1');
    await userEvent.click(screen.getByRole('button', { name: 'Buy BTC' }));

    expect(await screen.findByRole('alert')).toHaveTextContent('Order breaches a risk limit');
    expect(screen.getByText('Price is more than 10% away from the last trade price')).toBeInTheDocument();
  });

  it('shows the allowed price range and blocks prices outside it before calling the server', async () => {
    const api = fakeApi();
    renderWithServices(<OrderForm instrument={BTC} referencePrice="78" />, { api, signedInAs: 'alice' });

    expect(screen.getByText('Allowed 70.2 – 85.8 (±10% of index price 78)')).toBeInTheDocument();
    await userEvent.type(price(), '50000');
    await userEvent.type(quantity(), '1');
    await userEvent.click(screen.getByRole('button', { name: 'Buy BTC' }));

    expect(screen.getByText('Must be between 70.2 and 85.8 (±10% of the index price 78)')).toBeInTheDocument();
    expect(api.placeOrder).not.toHaveBeenCalled();
  });

  it('puts the server\'s specific reason in the error banner, not just the summary', async () => {
    const api = fakeApi({
      placeOrder: vi.fn().mockRejectedValue(new ApiError(422, 'Order rejected', 'Order breaches a risk limit', [
        { field: 'quantity', code: 'MAX_NOTIONAL_EXCEEDED', message: 'Order value 6000000 exceeds the maximum of 5000000' },
      ])),
    });
    renderWithServices(<OrderForm instrument={{ ...BTC, maxOrderNotional: null }} />, { api, signedInAs: 'alice' });

    await userEvent.type(price(), '60000');
    await userEvent.type(quantity(), '100');
    await userEvent.click(screen.getByRole('button', { name: 'Buy BTC' }));

    expect(await screen.findByRole('alert'))
      .toHaveTextContent('Order breaches a risk limit: Order value 6000000 exceeds the maximum of 5000000');
  });

  it('fills the price from a book click and disables trading when halted', async () => {
    const { rerender } = renderWithServices(<OrderForm instrument={BTC} suggestedPrice={{ price: '49990.5', nonce: 1 }} />,
      { signedInAs: 'alice' });
    await waitFor(() => expect(price()).toHaveValue('49990.5'));

    rerender(<OrderForm instrument={{ ...BTC, status: 'HALTED' }} />);
    expect(screen.getByRole('button', { name: 'Trading halted' })).toBeDisabled();
  });
});
