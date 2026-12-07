/** Local wall-clock time with seconds, e.g. "14:03:27". */
export function formatTime(iso: string): string {
  return new Date(iso).toLocaleTimeString([], { hour: '2-digit', minute: '2-digit', second: '2-digit', hour12: false });
}

const STATUS_LABELS: Record<string, string> = {
  NEW: 'Open',
  PARTIALLY_FILLED: 'Partially filled',
  FILLED: 'Filled',
  CANCELLED: 'Cancelled',
  REJECTED: 'Rejected',
};

export function statusLabel(status: string): string {
  return STATUS_LABELS[status] ?? status;
}
