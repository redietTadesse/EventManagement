import ProgrammeGuide from './ProgrammeGuide';
import { RoomAtlas, OrganizerLibrary } from './PublicVenueGuide';
import { proposedWindow } from '../utils/proposalBuilder';
import AppearanceChoice from './Appearance';
import { useEffect, useRef, useState } from 'react';
import { Link, useLocation, useNavigate } from 'react-router-dom';
import {
  ArrowRightIcon, ArrowUpRightIcon, BuildingOffice2Icon,
  MapPinIcon, PlusIcon, SparklesIcon, Squares2X2Icon,
} from '@heroicons/react/24/outline';
import { useApp } from '../context/AppContext';
import { ROLE_DASHBOARDS } from '../utils/roles';
import Brand from './Brand';
import BookingWalkthrough from './BookingWalkthrough';
import EventPlanForm from './EventPlanForm';
import api from '../api/axios';

const venueProfile = 'https://portal.iccaworld.org/member-suppliers/detail/?id=18b7dac1-0a00-f111-8407-000d3a648fcc';
const photoSource = 'https://www.ena.et/web/eng/w/eng_6075186';
const directions = 'https://www.google.com/maps/search/?api=1&query=Addis+International+Convention+Center%2C+Addis+Ababa';

const spaces = [
  { name: 'Multipurpose halls', detail: '2 column-free halls', icon: BuildingOffice2Icon,
    description: 'Open floor plans and high ceilings for plenary sessions, exhibitions, and large assemblies.',
    uses: 'Conferences · Trade shows · Assemblies' },
  { name: 'Meeting rooms', detail: '8 flexible rooms', icon: Squares2X2Icon,
    description: 'Smaller spaces for workshops, breakout sessions, and meetings alongside a larger program.',
    uses: 'Workshops · Seminars · Breakouts' },
  { name: 'Outdoor amphitheater', detail: '15,000 m² outdoors', icon: SparklesIcon,
    description: 'An open-air setting for cultural programs, performances, and outdoor exhibitions.',
    uses: 'Performances · Festivals · Exhibitions' },
];

const stats = [
  ['10', 'event spaces', 'Two column-free halls and eight meeting rooms'],
  ['15,000 m²', 'outdoor amphitheater', 'Open-air programs, performances and exhibitions'],
  ['1,200+', 'parking spaces', 'On-site parking for delegates and exhibitors'],
  ['7 days', 'payment protection', 'Signed agreements hold the venue while payment is arranged'],
];

const amenities = [
  ['Event technology', 'Audiovisual facilities and logistics support'],
  ['On-site catering', 'Food and beverage service for events'],
  ['Parking', 'Space for more than 1,200 vehicles'],
];

const questions = [
  ['What if my guests fit in theatre seating but need desks?', 'Choose classroom in the room guide and enter your attendance. The guide calculates the seat shortfall and can suggest a room that fits everyone with desks.'],
  ['Can two clients inquire about the same dates?', 'Yes. Inquiries and tentative proposals can overlap. Once both parties sign a contract, its seven-day payment hold protects the venue window while payment is arranged.'],
  ['What should I include if I need external services?', 'List the services, your preferred vendors and any setup requirements in the inquiry. A preference guides the coordinator. A vendor commitment is recorded when an offer is accepted.'],
  ['Can I check dates before submitting an inquiry?', 'Yes. Sign in to the client workspace to see active venues that fit your dates, event type, and expected attendance.'],
  ['When is my venue reserved?', 'Acceptance marks the proposal as tentative. Both signatures start a seven-day payment hold. Your coordinator checks the receipt to book the room.'],
  ['Can I change the proposal?', 'You can request revisions from your inquiry page while reviewing a proposal. Your coordinator can update it for another review.'],
];

const shell = 'mx-auto w-full max-w-7xl px-5 sm:px-8 lg:px-12';
const sectionTitle = 'font-sans font-semibold text-4xl leading-tight tracking-tight sm:text-5xl';
const subtleLink = 'inline-flex items-center gap-2 text-sm font-semibold hover:underline';

function LocalEmailTest() {
  const [availability, setAvailability] = useState({ checked: false, enabled: false, error: '' });
  const [recipient, setRecipient] = useState('');
  const [sending, setSending] = useState(false);
  const [message, setMessage] = useState('');
  const [sendError, setSendError] = useState('');

  useEffect(() => {
    if (!import.meta.env.DEV) return;
    let active = true;
    api.get('/email-test/status')
      .then(({ data }) => {
        if (active) setAvailability({ checked: true, enabled: data.enabled === true, error: '' });
      })
      .catch(() => {
        if (active) setAvailability({ checked: true, enabled: false, error: 'Email test is unavailable.' });
      });
    return () => { active = false; };
  }, []);

  if (!import.meta.env.DEV) return null;

  async function sendTestEmail(event) {
    event.preventDefault();
    setSending(true);
    setMessage('');
    setSendError('');
    try {
      const { data } = await api.post('/email-test', { recipient: recipient.trim() });
      setMessage(data.message);
      setRecipient('');
    } catch (failure) {
      setSendError(failure.response?.data?.message || 'Could not request the test email.');
    } finally {
      setSending(false);
    }
  }

  const unavailableMessage = availability.error
    || (!availability.checked ? 'Checking email test availability…'
      : !availability.enabled ? 'Enable APP_EMAIL_ENABLED and APP_EMAIL_PUBLIC_TEST_ENABLED in the backend to send.' : '');

  return <section aria-label="Local email test" className="border-t border-brand-border bg-brand-wash">
    <div className={`${shell} py-5`}>
      <>
        <form onSubmit={sendTestEmail} className="flex flex-wrap items-end gap-2">
          <div className="min-w-60 flex-1">
            <label htmlFor="public-email-test-recipient" className="mb-1 block text-xs font-medium text-slate-700">Local email test · active account email</label>
            <input id="public-email-test-recipient" type="email" required maxLength={254}
              value={recipient} onChange={event => setRecipient(event.target.value)}
              placeholder="registered-user@example.com"
              className="w-full rounded-lg border border-slate-300 bg-white px-3 py-2 text-sm" />
          </div>
          <button type="submit" disabled={sending || !availability.enabled}
            className="rounded-lg border border-slate-300 bg-white px-3 py-2 text-sm font-medium text-slate-700 disabled:opacity-50">
            {sending ? 'Sending…' : 'Send test email'}
          </button>
        </form>
        <p role={unavailableMessage ? 'status' : undefined} className="mt-1 text-xs text-slate-500">
          {unavailableMessage || 'For local testing only. A test is attempted only for an active registered account.'}
        </p>
        {message && <p role="status" className="mt-2 text-xs text-emerald-700">{message}</p>}
        {sendError && <p role="alert" className="mt-2 text-xs text-rose-700">{sendError}</p>}
      </>
    </div>
  </section>;
}

export default function LandingPage() {
  const { state: { currentUser, loading } } = useApp();
  const { hash } = useLocation();
  const navigate = useNavigate();
  const form = useRef(null);
  const [roomName, setRoomName] = useState('');
  const [draft, setDraft] = useState({});
  const meetingWindow = draft.eventType === 'meeting'
    ? proposedWindow({ eventDate: draft.date, endDate: draft.endDate }, {}, 'meeting') : null;
  function planRoom(name, layout, guests) {
    setRoomName(name);
    if (form.current) {
      form.current.elements.tableSetup.value = layout;
      if (guests != null) form.current.elements.attendees.value = String(guests);
      setDraft(Object.fromEntries(new FormData(form.current)));
    }
  }
  function findVenues(query) {
    if (roomName) query.set('exploredRoom', roomName);
    navigate('/client/venues?' + query);
  }
  const dashboard = ROLE_DASHBOARDS[currentUser?.role];
  const canPlan = !currentUser || currentUser.role === 'CLIENT';

  useEffect(() => { document.title = 'Addis International Convention Center · Event Portal'; }, []);
  useEffect(() => {
    const target = hash && document.getElementById(hash.slice(1));
    if (target) target.scrollIntoView();
    else window.scrollTo(0, 0);
  }, [hash]);

  return <div className="aicc-public festival-site">
    <a className="skip-link" href="#main-content">Skip to content</a>
    <header className="public-header">
      <div className={`${shell} public-header-inner`}>
        <Brand compact light />
        <nav aria-label="Explore AICC">
          <a href="#atlas">Room guide</a>
          <a href="#plan">Find venues</a>
          <a href="#booking">How to book</a>
          <a href="#venues">Spaces</a>
          <a href="#resources">Resources</a>
        </nav>
        <div className="public-header-actions">
          <AppearanceChoice />
          {dashboard
            ? <Link to={dashboard} className="lp-cta">My workspace <ArrowRightIcon className="h-4 w-4" aria-hidden="true" /></Link>
            : <Link to="/login" className="lp-cta">Sign in <ArrowRightIcon className="h-4 w-4" aria-hidden="true" /></Link>}
        </div>
      </div>
    </header>

    <main id="main-content" tabIndex={-1}>
      <RoomAtlas onPlan={canPlan ? planRoom : undefined} />
      <section id="plan" aria-labelledby="plan-title" className={`${shell} public-search`}>
        <div className="public-search-panel">
          <div className="public-search-heading"><h2 id="plan-title">Find your venue</h2>
            {!currentUser && <p>Sign in to see your results.</p>}</div>
          {canPlan ? <EventPlanForm plan={{ eventType: 'conference' }}
            formRef={form} onSearch={findVenues} onPlanChange={setDraft}
            className="public-search-form">
            <button type="submit" disabled={loading} className="btn-primary">Find venues <ArrowRightIcon className="h-4 w-4" aria-hidden="true" /></button>
          </EventPlanForm> : <div className="py-4">
            <p className="mb-4 text-sm text-slate-700">Venue searches and inquiries are available in the client workspace.</p>
            <Link className="btn-outline" to={dashboard || '/login'}>Open my workspace <ArrowRightIcon className="h-4 w-4" aria-hidden="true" /></Link>
          </div>}
        </div>
      </section>

      <section className="lp-stats" aria-label="AICC at a glance">
        <dl className={`${shell} lp-stats-grid`}>
          {stats.map(([value, label, detail]) => <div key={label}>
            <dt>{value}</dt>
            <dd><strong>{label}</strong><span>{detail}</span></dd>
          </div>)}
        </dl>
      </section>

      {canPlan && (roomName || draft.eventType === 'meeting' || ['exhibition','trade_show'].includes(draft.eventType)) && <aside className="planning-note" aria-live="polite">
        {roomName && <strong>Checking {roomName} alongside other matching rooms.</strong>}
        {draft.eventType === 'meeting' && <p>{meetingWindow ? 'Estimated venue window: ' + meetingWindow.from + ' through ' + meetingWindow.through + ' (' + meetingWindow.days + ' days).' : 'Allow one day before the meeting for setup and one day afterward for takedown.'}</p>}
        {['exhibition','trade_show'].includes(draft.eventType) && <p>Allow at least seven venue days, including setup and takedown. Your proposal will show the full window.</p>}
      </aside>}
      <ProgrammeGuide onUse={canPlan ? item => {
        if (!form.current) return;
        form.current.elements.eventType.value = item.type;
        form.current.elements.tableSetup.value = item.layout;
        setDraft(Object.fromEntries(new FormData(form.current)));
      } : undefined}/>
      <section id="booking" aria-labelledby="booking-title" className={`${shell} lp-band`}>
        <div className="lp-band-head">
          <div>
            <p className="eyebrow mb-3">Booking your event</p>
            <h2 id="booking-title" className={sectionTitle}>What happens after an inquiry?</h2>
          </div>
          <p className="max-w-lg text-sm leading-relaxed sm:text-base">
            See what to expect from your first request through venue confirmation.
          </p>
        </div>
        <BookingWalkthrough />
        {canPlan && <Link to="/client/new-inquiry" className={`${subtleLink} mt-6`}>Start an inquiry <ArrowRightIcon className="h-4 w-4" aria-hidden="true" /></Link>}
      </section>

      <section id="venues" aria-labelledby="venues-title" className={`${shell} scroll-mt-5 py-14 sm:py-20`}>
        <div className="grid items-end gap-4 lg:grid-cols-[1fr_0.65fr]">
          <div>
            <p className="eyebrow mb-3">The convention center</p>
            <h2 id="venues-title" className={`${sectionTitle} lp-heading-dark`}>Spaces for every part of your program</h2>
          </div>
          <p className="max-w-lg text-sm leading-relaxed text-slate-600 sm:text-base">Host the main program in a large hall, move into smaller rooms for breakouts, or take the event outdoors.</p>
        </div>
        <ul className="lp-spaces">
          {spaces.map(({ name, detail, description, uses, icon: Icon }, index) => <li key={name} className="lp-space">
            <div className="lp-space-banner">
              <Icon className="lp-space-icon" aria-hidden="true" />
              <span>{detail}</span>
            </div>
            <div className="lp-space-body">
              <h3>{name}</h3>
              <p>{description}</p>
              <ul className="lp-space-tags">{uses.split('·').map(use => <li key={use}>{use.trim()}</li>)}</ul>
            </div>
            <ArrowUpRightIcon className="lp-space-arrow" aria-hidden="true" />
          </li>)}
        </ul>
        <dl className="lp-amenities">
          {amenities.map(([name, description]) => <div key={name}>
            <dt>{name}</dt>
            <dd>{description}</dd>
          </div>)}
        </dl>
        <div className="mt-6 flex flex-wrap items-center justify-between gap-3">
          <a href={venueProfile} className="text-xs text-slate-600 underline underline-offset-2">AICC venue profile on ICCA</a>
          {canPlan && <Link to="/client/venues" className={`${subtleLink} lp-link-accent`}>Browse the venue directory <ArrowRightIcon className="h-4 w-4" aria-hidden="true" /></Link>}
        </div>
      </section>

      <OrganizerLibrary />
      <figure className="venue-panorama"><img src={import.meta.env.BASE_URL + 'aicc-venue.jpg'} loading="lazy" alt="Aerial view of the convention center in Addis Ababa at dusk"/><figcaption><span>Addis International Convention Center · CMC roundabout</span><a href={photoSource}>Photo: Ethiopian News Agency</a></figcaption></figure>
      <section id="visit" aria-labelledby="visit-title" className="scroll-mt-5 py-14 sm:py-18">
        <div className={`${shell} grid gap-9 lg:grid-cols-[0.85fr_1.15fr] lg:gap-16`}>
          <div className="lp-contact">
            <p className="atlas-label">Location &amp; contact</p>
            <h2 id="visit-title" className={sectionTitle}>Visit AICC</h2>
            <p className="mt-4 flex items-start gap-2 text-sm leading-relaxed text-slate-300">
              <MapPinIcon className="mt-0.5 h-5 w-5 shrink-0 text-brand-peach" aria-hidden="true" />
              <span>CMC roundabout<br />Addis Ababa, Ethiopia</span>
            </p>
            <div className="mt-6 flex flex-wrap gap-3">
              <a href={directions} className="btn-primary">Get directions <ArrowUpRightIcon className="h-4 w-4" aria-hidden="true" /></a>
              <a href="mailto:marketing@aicc.et" className="lp-btn-ghost">Email AICC</a>
              <a href="tel:+251912770778" className="lp-btn-ghost">+251 912 770778</a>
            </div>
          </div>
          <div>
            <h3 className="lp-faq-title">Frequently asked questions</h3>
            <div className="lp-faq">
              {questions.map(([question, answer]) => <details key={question} className="lp-faq-item">
                <summary>
                  <span>{question}</span>
                  <PlusIcon className="h-4 w-4 shrink-0" aria-hidden="true" />
                </summary>
                <p>{answer}</p>
              </details>)}
            </div>
          </div>
        </div>
      </section>

    </main>

    <LocalEmailTest />
    <footer className="lp-footer">
      <div className={`${shell} lp-footer-inner`}>
        <div className="lp-footer-brand">
          <Brand light />
          <p>The Addis Ababa convention center for conferences, exhibitions and gatherings of every scale.</p>
        </div>
        <nav className="lp-footer-links" aria-label="Footer">
          <a href="#atlas">Room guide</a>
          <a href="#booking">How to book</a>
          <a href="#venues">Spaces</a>
          <a href="#resources">Resources</a>
          <a href="#visit">Location &amp; contact</a>
        </nav>
        <div className="lp-footer-contact">
          <a href="mailto:marketing@aicc.et">marketing@aicc.et</a>
          <a href="tel:+251912770778">+251 912 770778</a>
          <span>CMC roundabout, Addis Ababa</span>
        </div>
      </div>
      <div className={`${shell} lp-footer-bottom`}>
        <span>© 2026 Addis International Convention Center</span>
        <span>Event management portal</span>
      </div>
    </footer>
  </div>;
}
