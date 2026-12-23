import { useState, useMemo, useEffect } from 'react';
import { Link } from 'react-router-dom';
import Layout from './Layout';
import { statusLabel } from '../utils/status';
import { proposalLabel } from '../utils/proposalReview';
import { useApp } from '../context/AppContext';

// Helper: get number of days in a month
const getDaysInMonth = (year, month) => new Date(year, month + 1, 0).getDate();

// Helper: get the day of week for the first day of a month (0=Sun, 1=Mon, ...6=Sat)
const getFirstDayOfWeek = (year, month) => new Date(year, month, 1).getDay();

// Helper: convert day-of-week to Monday-first index (0=Mon, ...6=Sun)
const mondayFirstIndex = (day) => (day === 0 ? 6 : day - 1);

// Helper: format date as YYYY-MM-DD
const formatDateKey = (year, month, day) => {
  const m = String(month + 1).padStart(2, '0');
  const d = String(day).padStart(2, '0');
  return `${year}-${m}-${d}`;
};

const CONFIRMED_STATUSES = new Set(['CONFIRMED', 'COMPLETED', 'EVENT_CREATED']);

const toCalendarItem = (inquiry) => {
  if (!inquiry?.eventDate) return null;
  const date = String(inquiry.eventDate).slice(0, 10);
  const converted = Boolean(inquiry.event);
  const rawStatus = inquiry.event?.status || inquiry.status || '';
  return {
    id: converted ? inquiry.event.id : `inq-${inquiry.id}`,
    name: inquiry.event?.name || inquiry.eventName || (inquiry.eventType ? proposalLabel(inquiry.eventType) : 'Event request'),
    date,
    type: converted ? 'event' : 'inquiry',
    status: CONFIRMED_STATUSES.has(rawStatus) ? 'confirmed' : 'pending',
    href: converted
      ? `/coordinator/events/${inquiry.event.id}`
      : `/coordinator/inquiries/${inquiry.id}`,
  };
};

const WEEKDAYS = ['Mon', 'Tue', 'Wed', 'Thu', 'Fri', 'Sat', 'Sun'];
const MONTHS = [
  'January', 'February', 'March', 'April', 'May', 'June',
  'July', 'August', 'September', 'October', 'November', 'December'
];

const EVENT_TYPE_COLORS = {
  event: 'bg-indigo-600',
  inquiry: 'bg-brand-peach',
};

const EVENT_TYPE_BADGES = {
  event: 'badge-indigo',
  inquiry: 'badge-peach',
};

export default function Calendar() {
  const today = new Date();
  const [currentYear, setCurrentYear] = useState(today.getFullYear());
  const [currentMonth, setCurrentMonth] = useState(today.getMonth());
  const [selectedDate, setSelectedDate] = useState(null);
  const { state, fetchInquiries } = useApp();
  const { inquiries, loading } = state;

  useEffect(() => {
    fetchInquiries();
  }, [fetchInquiries]);

  const events = useMemo(
    () => (inquiries || []).map(toCalendarItem).filter(Boolean),
    [inquiries]
  );

  // Build a map of date -> events
  const eventsByDate = useMemo(() => {
    const map = {};
    events.forEach((event) => {
      if (!map[event.date]) map[event.date] = [];
      map[event.date].push(event);
    });
    return map;
  }, [events]);

  // Calendar grid calculation
  const daysInMonth = getDaysInMonth(currentYear, currentMonth);
  const firstDayOfWeek = getFirstDayOfWeek(currentYear, currentMonth);
  const startOffset = mondayFirstIndex(firstDayOfWeek);

  // Previous month days to fill the grid
  const prevMonth = currentMonth === 0 ? 11 : currentMonth - 1;
  const prevYear = currentMonth === 0 ? currentYear - 1 : currentYear;
  const daysInPrevMonth = getDaysInMonth(prevYear, prevMonth);

  // Build calendar cells
  const calendarCells = [];

  // Previous month trailing days
  for (let i = startOffset - 1; i >= 0; i--) {
    const day = daysInPrevMonth - i;
    calendarCells.push({
      day,
      year: prevYear,
      month: prevMonth,
      isCurrentMonth: false,
      isToday: false,
    });
  }

  // Current month days
  for (let day = 1; day <= daysInMonth; day++) {
    const dateKey = formatDateKey(currentYear, currentMonth, day);
    const isToday =
      today.getDate() === day &&
      today.getMonth() === currentMonth &&
      today.getFullYear() === currentYear;

    calendarCells.push({
      day,
      year: currentYear,
      month: currentMonth,
      isCurrentMonth: true,
      isToday,
      dateKey,
      dayEvents: eventsByDate[dateKey] || [],
    });
  }

  // Next month leading days to fill remaining cells
  const nextMonth = currentMonth === 11 ? 0 : currentMonth + 1;
  const nextYear = currentMonth === 11 ? currentYear + 1 : currentYear;
  const remainingCells = 42 - calendarCells.length; // 6 rows * 7 cols
  for (let day = 1; day <= remainingCells; day++) {
    calendarCells.push({
      day,
      year: nextYear,
      month: nextMonth,
      isCurrentMonth: false,
      isToday: false,
    });
  }

  // Navigation handlers
  const goToPrevMonth = () => {
    if (currentMonth === 0) {
      setCurrentMonth(11);
      setCurrentYear(currentYear - 1);
    } else {
      setCurrentMonth(currentMonth - 1);
    }
    setSelectedDate(null);
  };

  const goToNextMonth = () => {
    if (currentMonth === 11) {
      setCurrentMonth(0);
      setCurrentYear(currentYear + 1);
    } else {
      setCurrentMonth(currentMonth + 1);
    }
    setSelectedDate(null);
  };

  const goToToday = () => {
    setCurrentYear(today.getFullYear());
    setCurrentMonth(today.getMonth());
    setSelectedDate(formatDateKey(today.getFullYear(), today.getMonth(), today.getDate()));
  };

  // Handle date click
  const handleDateClick = (cell) => {
    if (!cell.isCurrentMonth) {
      // Navigate to that month
      setCurrentYear(cell.year);
      setCurrentMonth(cell.month);
      setSelectedDate(formatDateKey(cell.year, cell.month, cell.day));
      return;
    }
    setSelectedDate(cell.dateKey);
  };

  // Get events for selected date
  const selectedDateEvents = selectedDate ? eventsByDate[selectedDate] || [] : [];

  // Stats
  const totalEvents = events.length;
  const confirmedEvents = events.filter((e) => e.status === 'confirmed').length;
  const pendingEvents = events.filter((e) => e.status === 'pending').length;

  return (
    <Layout title="Calendar">
      <div className="page-enter space-y-6">
        {/* Header */}
        <div className="flex flex-col sm:flex-row sm:items-center sm:justify-between gap-4">
          <div>
            <h1 className="text-2xl font-bold text-slate-900">Calendar</h1>
            {loading && <p className="text-xs text-slate-500 mt-1">Refreshing…</p>}
            <p className="text-sm text-slate-500 mt-1">
              Inquiries and converted events by event date.
            </p>
          </div>
          <button onClick={goToToday} className="btn-primary">
            Today
          </button>
        </div>

        {/* Stats */}
        <div className="grid grid-cols-1 sm:grid-cols-3 gap-4">
          <div className="stat-card">
            <div className="text-sm text-slate-500">Total Events</div>
            <div className="text-2xl font-bold text-slate-900 mt-1">{totalEvents}</div>
          </div>
          <div className="stat-card">
            <div className="text-sm text-slate-500">Confirmed</div>
            <div className="text-2xl font-bold text-indigo-600 mt-1">{confirmedEvents}</div>
          </div>
          <div className="stat-card">
            <div className="text-sm text-slate-500">Pending</div>
            <div className="text-2xl font-bold text-amber-600 mt-1">{pendingEvents}</div>
          </div>
        </div>

        <div className="grid grid-cols-1 lg:grid-cols-3 gap-6">
          {/* Calendar Grid */}
          <div className="lg:col-span-2">
            <div className="card">
              {/* Month Navigation */}
              <div className="flex items-center justify-between mb-4 sm:mb-6">
                <button
                  onClick={goToPrevMonth}
                  className="btn-outline p-2 hover:bg-slate-100 transition-colors"
                  aria-label="Previous month"
                >
                  <svg className="w-5 h-5" fill="none" stroke="currentColor" viewBox="0 0 24 24">
                    <path strokeLinecap="round" strokeLinejoin="round" strokeWidth={2} d="M15 19l-7-7 7-7" />
                  </svg>
                </button>
                <h2 className="text-base sm:text-lg font-semibold text-slate-900">
                  {MONTHS[currentMonth]} {currentYear}
                </h2>
                <button
                  onClick={goToNextMonth}
                  className="btn-outline p-2 hover:bg-slate-100 transition-colors"
                  aria-label="Next month"
                >
                  <svg className="w-5 h-5" fill="none" stroke="currentColor" viewBox="0 0 24 24">
                    <path strokeLinecap="round" strokeLinejoin="round" strokeWidth={2} d="M9 5l7 7-7 7" />
                  </svg>
                </button>
              </div>

              {/* Weekday Headers */}
              <div className="grid grid-cols-7 gap-1 mb-2">
                {WEEKDAYS.map((day) => (
                  <div
                    key={day}
                    className="text-center text-[10px] sm:text-xs font-semibold text-slate-500 uppercase py-1 sm:py-2"
                  >
                    {day.charAt(0)}
                  </div>
                ))}
              </div>

              {/* Calendar Days Grid */}
              <div className="grid grid-cols-7 gap-1">
                {calendarCells.map((cell, index) => {
                  const dateKey = cell.dateKey || formatDateKey(cell.year, cell.month, cell.day);
                  const isSelected = selectedDate === dateKey;
                  const hasEvents = cell.dayEvents && cell.dayEvents.length > 0;

                  let cellClasses =
                    'relative flex flex-col items-center justify-center rounded-lg p-1 sm:p-2 min-h-[2.5rem] sm:min-h-[3rem] cursor-pointer transition-all duration-150 active:scale-95 ';

                  if (!cell.isCurrentMonth) {
                    // Non-active dates (other months)
                    cellClasses += 'text-slate-300 bg-slate-50/50 cursor-pointer hover:bg-slate-100 ';
                  } else if (cell.isToday) {
                    // Today
                    cellClasses +=
                      'bg-indigo-600 text-white font-bold shadow-md hover:bg-indigo-700 ';
                  } else if (isSelected) {
                    // Selected date
                    cellClasses +=
                      'bg-indigo-100 text-indigo-700 font-semibold ring-2 ring-indigo-500 ';
                  } else if (hasEvents) {
                    // Active dates (current month, has events)
                    cellClasses +=
                      'bg-indigo-50 text-indigo-800 font-medium hover:bg-indigo-100 hover:shadow-sm ';
                  } else {
                    // Non-active dates (current month, no events)
                    cellClasses += 'text-slate-600 bg-white hover:bg-slate-50 hover:shadow-sm ';
                  }

                  return (
                    <div
                      key={`${index}-${dateKey}`}
                      className={cellClasses}
                      onClick={() => handleDateClick(cell)}
                    >
                      <span className="text-xs sm:text-sm">{cell.day}</span>

                      {/* Event indicators for active dates */}
                      {cell.isCurrentMonth && hasEvents && (
                        <div className="flex gap-0.5 mt-1">
                          {cell.dayEvents.slice(0, 3).map((event, i) => (
                            <div
                              key={i}
                              className={`w-1.5 h-1.5 rounded-full ${EVENT_TYPE_COLORS[event.type] || 'bg-slate-400'}`}
                            />
                          ))}
                        </div>
                      )}

                      {/* Today indicator */}
                      {cell.isToday && (
                        <div className="absolute -top-0.5 -right-0.5 w-2 h-2 bg-amber-400 rounded-full" />
                      )}
                    </div>
                  );
                })}
              </div>

              {/* Legend - Hidden on mobile, shown on desktop */}
              <div className="hidden sm:block mt-6 pt-4 border-t border-slate-100">
                <div className="flex flex-wrap gap-4 text-xs text-slate-500">
                  <div className="flex items-center gap-1.5">
                    <div className="w-3 h-3 rounded bg-indigo-600" />
                    <span>Today</span>
                  </div>
                  <div className="flex items-center gap-1.5">
                    <div className="w-3 h-3 rounded bg-indigo-500" />
                    <span>Active Date (has events)</span>
                  </div>
                  <div className="flex items-center gap-1.5">
                    <div className="w-3 h-3 rounded bg-slate-200" />
                    <span>Non-active Date</span>
                  </div>
                  <div className="flex items-center gap-1.5">
                    <div className="w-3 h-3 rounded bg-indigo-100 ring-1 ring-indigo-500" />
                    <span>Selected</span>
                  </div>
                </div>
              </div>
            </div>
          </div>

          {/* Event Details Panel - Mobile: Modal-like, Desktop: Sidebar */}
          <div className="lg:col-span-1">
            <div className="card sticky top-6 lg:top-8">
              {selectedDate ? (
                <>
                  <div className="flex items-center justify-between mb-2">
                    <h3 className="text-base sm:text-lg font-semibold text-slate-900">
                      {new Date(selectedDate + 'T00:00:00').toLocaleDateString('en-US', {
                        weekday: 'short',
                        month: 'short',
                        day: 'numeric',
                      })}
                    </h3>
                    <button
                      onClick={() => setSelectedDate(null)}
                      className="text-slate-400 hover:text-slate-600 transition-colors"
                    >
                      ✕
                    </button>
                  </div>
                  <p className="text-xs sm:text-sm text-slate-500 mb-4">
                    {selectedDateEvents.length} event{selectedDateEvents.length !== 1 ? 's' : ''} scheduled
                  </p>

                  {selectedDateEvents.length > 0 ? (
                    <div className="space-y-2 sm:space-y-3">
                      {selectedDateEvents.map((event) => (
                        <Link
                          key={event.id}
                          to={event.href}
                          className="block p-3 rounded-lg border border-slate-200 hover:border-slate-300 hover:shadow-sm transition-all active:scale-[0.98]"
                        >
                          <div className="flex items-start justify-between gap-2">
                            <div className="flex-1 min-w-0">
                              <div className="font-medium text-slate-900 truncate text-sm">
                                {event.name}
                              </div>
                              <div className="flex items-center gap-2 mt-1 flex-wrap">
                                <span className={`badge ${EVENT_TYPE_BADGES[event.type] || 'badge-gray'}`}>
                                  {event.type}
                                </span>
                                <span
                                  className={`badge ${
                                    event.status === 'confirmed'
                                      ? 'badge-indigo'
                                      : 'badge-amber'
                                  }`}
                                >
                                  {statusLabel(event.status)}
                                </span>
                              </div>
                            </div>
                            <div
                              className={`w-2 h-2 rounded-full mt-2 flex-shrink-0 ${
                                EVENT_TYPE_COLORS[event.type] || 'bg-slate-400'
                              }`}
                            />
                          </div>
                        </Link>
                      ))}
                    </div>
                  ) : (
                    <div className="text-center py-6 sm:py-8">
                      <div className="text-slate-400 mb-2">
                        <svg className="w-10 h-10 sm:w-12 sm:h-12 mx-auto" fill="none" stroke="currentColor" viewBox="0 0 24 24">
                          <path
                            strokeLinecap="round"
                            strokeLinejoin="round"
                            strokeWidth={1.5}
                            d="M8 7V3m8 4V3m-9 8h10M5 21h14a2 2 0 002-2V7a2 2 0 00-2-2H5a2 2 0 00-2 2v12a2 2 0 002 2z"
                          />
                        </svg>
                      </div>
                      <p className="text-sm text-slate-500">No events on this date</p>
                      <p className="text-xs text-slate-500 mt-1">
                        Select an active date to see events
                      </p>
                    </div>
                  )}
                </>
              ) : (
                <div className="text-center py-6 sm:py-8">
                  <div className="text-slate-400 mb-2">
                    <svg className="w-10 h-10 sm:w-12 sm:h-12 mx-auto" fill="none" stroke="currentColor" viewBox="0 0 24 24">
                      <path
                        strokeLinecap="round"
                        strokeLinejoin="round"
                        strokeWidth={1.5}
                        d="M8 7V3m8 4V3m-9 8h10M5 21h14a2 2 0 002-2V7a2 2 0 00-2-2H5a2 2 0 00-2 2v12a2 2 0 002 2z"
                      />
                    </svg>
                  </div>
                  <p className="text-sm text-slate-500">Select a date</p>
                  <p className="text-xs text-slate-500 mt-1">
                    Click on any date to view its events
                  </p>
                </div>
              )}

              {/* Upcoming Events */}
              <div className="mt-4 sm:mt-6 pt-4 border-t border-slate-100">
                <h4 className="text-xs sm:text-sm font-semibold text-slate-700 mb-3">Upcoming Events</h4>
                <div className="space-y-2">
                  {events
                    .filter((e) => e.date >= formatDateKey(today.getFullYear(), today.getMonth(), today.getDate()))
                    .sort((a, b) => a.date.localeCompare(b.date))
                    .slice(0, 5)
                    .map((event) => (
                      <div
                        key={event.id}
                        className="flex items-center gap-2 text-xs sm:text-sm p-2 rounded hover:bg-slate-50 cursor-pointer transition-colors active:bg-slate-100"
                        onClick={() => setSelectedDate(event.date)}
                      >
                        <div
                          className={`w-2 h-2 rounded-full flex-shrink-0 ${
                            EVENT_TYPE_COLORS[event.type] || 'bg-slate-400'
                          }`}
                        />
                        <span className="text-slate-700 truncate flex-1">{event.name}</span>
                        <span className="text-xs text-slate-500 flex-shrink-0">
                          {new Date(event.date + 'T00:00:00').toLocaleDateString('en-US', {
                            month: 'short',
                            day: 'numeric',
                          })}
                        </span>
                      </div>
                    ))}
                </div>
              </div>
            </div>
          </div>
        </div>
      </div>
    </Layout>
  );
}
