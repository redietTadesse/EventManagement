import { useState, useEffect } from 'react';
import Layout from '../components/Layout';
import api from '../api/axios';
import { useToast } from '../context/ToastContext';
import useApiResource from '../hooks/useApiResource';
import { proposalLabel } from '../utils/proposalReview';
import { formatEventDate } from './eventDetailModel';

const CATEGORIES = [
  'av',
  'catering',
  'security',
  'cleaning',
  'photography',
  'music',
];

const availabilityNames = { FREE: 'Available', PENDING: 'Offer awaiting reply', BOOKED: 'Booked' };

export default function AvailabilityGrid() {
  const { showToast } = useToast();
  const [category, setCategory] = useState('av');
  const [gridData, setGridData] = useState(null);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState('');
  const [formError, setFormError] = useState('');

  // State for the click popup/modal
  const [selectedCell, setSelectedCell] = useState(null);
  const [assignEventId, setAssignEventId] = useState('');
  const [assignReason, setAssignReason] = useState('');
  const [serviceOrder, setServiceOrder] = useState('');
  const [assigning, setAssigning] = useState(false);
  const events = useApiResource(selectedCell?.day.status === 'FREE' ? '/events' : null);
  const openEvents = events.data.filter(event => !['COMPLETED', 'CANCELLED', 'CLOSED'].includes(event.status));
  const chosenEvent = openEvents.find(event => String(event.id) === assignEventId);

  useEffect(() => {
    fetchGrid();
  }, [category]);

  const fetchGrid = async () => {
    setLoading(true);
    setError('');

    try {
      const res = await api.get(
        `/vendors/availability-grid?category=${category}&daysAhead=30`
      );
      setGridData(res.data);
    } catch (err) {
      setError('Failed to load availability grid.');
      console.error(err);
    } finally {
      setLoading(false);
    }
  };

  const getCellColor = (status) => {
    if (status === 'FREE') {
      return 'bg-indigo-100 hover:bg-indigo-200 border-indigo-300 cursor-pointer';
    }
    if (status === 'PENDING') {
      return 'bg-yellow-100 hover:bg-yellow-200 border-yellow-300 cursor-pointer';
    }
    if (status === 'BOOKED') {
      return 'bg-red-100 hover:bg-red-200 border-red-300 cursor-pointer';
    }
    return 'bg-gray-100 border-gray-200';
  };

  const handleCellClick = (vendor, day) => {
    setSelectedCell({ vendor, day });
  };

  const closeModal = () => {
    setSelectedCell(null);
    setAssignEventId('');
    setAssignReason('');
    setServiceOrder('');
    setFormError('');
  };

  const handleAssign = async () => {
    if (!chosenEvent) {
      setFormError('Choose an event.');
      return;
    }

    if (!assignReason.trim()) {
      setFormError('Please enter a reason for this coordinator assignment.');
      return;
    }

    setFormError('');
    setAssigning(true);

    try {
      await api.post(`/assignments/event/${assignEventId}/manual`, {
        category: category,
        vendorId: selectedCell.vendor.vendorId,
        reason: assignReason.trim(),
        serviceOrder: serviceOrder.trim(),
      });

      showToast(`Sent ${selectedCell.vendor.companyName} an offer for ${chosenEvent.name || 'the selected event'}.`, 'success');
      closeModal();
      fetchGrid();
    } catch (err) {
      showToast(err.response?.data?.message || 'Assignment failed', 'error');
    } finally {
      setAssigning(false);
    }
  };

  return (
    <Layout title="Availability Grid">
      <div className="space-y-4">
        <div className="flex justify-between items-center bg-white p-4 rounded-xl shadow">
          <div>
            <h2 className="text-lg font-medium text-gray-800">Vendor Availability</h2>
            <p className="text-sm text-gray-500">Next 30 days</p>
          </div>

          <div className="flex items-center gap-4">
            <div className="hidden md:flex space-x-4 text-xs font-medium">
              <div className="flex items-center">
                <div className="w-3 h-3 bg-indigo-300 mr-1 rounded-sm"></div> Free
              </div>
              <div className="flex items-center">
                <div className="w-3 h-3 bg-yellow-300 mr-1 rounded-sm"></div> Pending
              </div>
              <div className="flex items-center">
                <div className="w-3 h-3 bg-red-300 mr-1 rounded-sm"></div> Booked
              </div>
            </div>

            <select
              aria-label="Service category"
              value={category}
              onChange={(e) => setCategory(e.target.value)}
              className="px-4 py-2 border rounded-lg focus:ring-2 focus:ring-indigo-500 outline-none uppercase font-medium text-sm"
            >
              {CATEGORIES.map((cat) => (
                <option key={cat} value={cat}>
                  {proposalLabel(cat)}
                </option>
              ))}
            </select>
          </div>
        </div>

        {loading ? (
          <div className="text-center py-10 bg-white rounded-xl shadow">Loading vendor availability…</div>
        ) : error ? (
          <div className="text-center py-10 text-red-500 bg-white rounded-xl shadow">{error}</div>
        ) : (
          <div className="bg-white rounded-xl shadow overflow-hidden">
            <div className="overflow-x-auto" role="region" aria-label="Vendor availability by date" tabIndex={0}>
              <table className="w-full text-sm">
                <thead className="bg-gray-50 border-b border-gray-100">
                  <tr>
                    <th className="sticky left-0 bg-gray-50 z-10 px-4 py-3 text-left text-xs font-medium text-gray-500 uppercase min-w-[200px] border-r shadow-[2px_0_5px_-2px_rgba(0,0,0,0.1)]">
                      Vendor
                    </th>
                    {gridData?.vendors?.[0]?.days.map((day) => (
                      <th
                        key={day.date}
                        className="px-2 py-3 text-center text-xs font-medium text-gray-500 border-r min-w-[50px]"
                      >
                        {new Date(day.date).toLocaleDateString('en-US', {
                          month: 'short',
                          day: 'numeric',
                        })}
                      </th>
                    ))}
                  </tr>
                </thead>
                <tbody className="divide-y divide-gray-100">
                  {gridData?.vendors?.length === 0 ? (
                    <tr>
                      <td colSpan="31" className="px-4 py-8 text-center text-gray-500">
                        No active vendors found for this category.
                      </td>
                    </tr>
                  ) : (
                    gridData?.vendors?.map((vendor) => (
                      <tr key={vendor.vendorId} className="hover:bg-gray-50">
                        <td className="sticky left-0 bg-white z-10 px-4 py-3 font-medium text-gray-800 border-r shadow-[2px_0_5px_-2px_rgba(0,0,0,0.1)]">
                          {vendor.companyName}
                        </td>
                        {vendor.days.map((day) => (
                          <td
                            key={day.date}
                            className={`p-1 border-r text-center transition ${getCellColor(day.status)}`}
                          >
                            <button type="button" className="h-8 w-full" onClick={() => handleCellClick(vendor, day)}
                              aria-label={`${vendor.companyName}, ${formatEventDate(day.date)}, ${availabilityNames[day.status] || 'Availability unknown'}`} />
                          </td>
                        ))}
                      </tr>
                    ))
                  )}
                </tbody>
              </table>
            </div>
          </div>
        )}
      </div>

      {selectedCell && (
        <div className="fixed inset-0 bg-black bg-opacity-50 flex items-center justify-center z-50 p-4">
          <div className="bg-white rounded-xl shadow-xl max-w-md w-full p-6">
            <h3 className="text-xl font-bold mb-2">Vendor availability</h3>

            <div className="mb-4 text-sm text-gray-600 space-y-1">
              <p>
                <strong>Vendor:</strong> {selectedCell.vendor.companyName}
              </p>
              <p>
                <strong>Date:</strong> {new Date(selectedCell.day.date).toLocaleDateString()}
              </p>
              <p>
                <strong>Status:</strong>
                <span
                  className={`ml-2 px-2 py-1 rounded text-xs font-bold ${
                    selectedCell.day.status === 'FREE'
                      ? 'bg-indigo-100 text-indigo-700'
                      : selectedCell.day.status === 'PENDING'
                        ? 'bg-yellow-100 text-yellow-700'
                        : 'bg-red-100 text-red-700'
                  }`}
                >
                  {availabilityNames[selectedCell.day.status] || 'Availability unknown'}
                </span>
              </p>

              {selectedCell.day.status !== 'FREE' && (
                <div className="mt-4 p-3 bg-gray-50 rounded border">
                  <p>
                    <strong>Reason:</strong> {selectedCell.day.eventName || 'Vendor unavailable'}
                  </p>
                </div>
              )}
            </div>

            {selectedCell.day.status === 'FREE' && (
              <div className="mt-4 pt-4 border-t border-gray-200">
                <label htmlFor="vendor-offer-event" className="block text-sm font-medium text-gray-700 mb-1">Event</label>
                <select id="vendor-offer-event" value={assignEventId} disabled={events.loading || Boolean(events.error)}
                  onChange={(e) => { setAssignEventId(e.target.value); setFormError(''); }}
                  className="w-full px-3 py-2 border rounded-lg outline-none focus:ring-2 focus:ring-indigo-500 mb-3">
                  <option value="">{events.loading ? 'Loading events…' : openEvents.length ? 'Choose an event' : 'No events available'}</option>
                  {openEvents.map(event => <option key={event.id} value={event.id}>
                    {[event.name || 'Unnamed event', event.clientName, event.eventDate && formatEventDate(event.eventDate)].filter(Boolean).join(' · ')}
                  </option>)}
                </select>
                {events.error && <p role="alert" className="mb-3 text-sm text-rose-800">Could not load events.{' '}
                  <button type="button" className="underline" onClick={events.reload}>Try again</button></p>}

                <label htmlFor="vendor-offer-reason" className="block text-sm font-medium text-gray-700 mb-1">
                  Why are you choosing this vendor?
                </label>
                <textarea
                  id="vendor-offer-reason"
                  value={assignReason}
                  onChange={(e) => { setAssignReason(e.target.value); setFormError(''); }}
                  maxLength={500}
                  rows={2}
                  placeholder="Why are you choosing this vendor?"
                  className="w-full px-3 py-2 border rounded-lg outline-none focus:ring-2 focus:ring-indigo-500 mb-3"
                />

                <label htmlFor="vendor-offer-instructions" className="block text-sm font-medium text-gray-700 mb-1">
                  Instructions for the vendor
                </label>
                <textarea
                  id="vendor-offer-instructions"
                  value={serviceOrder}
                  onChange={(e) => setServiceOrder(e.target.value)}
                  rows={3}
                  placeholder="e.g. Arrive at 8:00 AM at Loading Dock B. Headcount: 150."
                  className="w-full px-3 py-2 border rounded-lg outline-none focus:ring-2 focus:ring-indigo-500"
                />

                {formError && <p role="alert" className="mt-3 rounded-lg border border-rose-200 bg-rose-50 p-3 text-sm text-rose-800">{formError}</p>}

                <button
                  onClick={handleAssign}
                  disabled={assigning || !chosenEvent || !assignReason.trim()}
                  className="mt-4 w-full bg-indigo-600 hover:bg-indigo-700 text-white px-4 py-2 rounded-lg font-medium transition disabled:opacity-50"
                >
                  {assigning ? 'Sending offer…' : 'Send offer'}
                </button>
              </div>
            )}

            <div className="mt-6 flex justify-end">
              <button onClick={closeModal} className="text-gray-500 hover:text-gray-800 font-medium">
                Close
              </button>
            </div>
          </div>
        </div>
      )}
    </Layout>
  );
}