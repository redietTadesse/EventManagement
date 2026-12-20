
import { useState } from 'react';
import { Link } from 'react-router-dom';
import { ArrowPathIcon, CheckCircleIcon, BellIcon, ClipboardDocumentListIcon, UsersIcon } from '@heroicons/react/24/outline';
import Layout from '../components/Layout';
import PageHeader from '../components/PageHeader';
import useApiResource from '../hooks/useApiResource';

const groups = [
  { key: 'VENDORS', title: 'Vendor offers', icon: UsersIcon },
  { key: 'REMINDERS', title: 'Booking reminders', icon: BellIcon },
  { key: 'PREPARATION', title: 'Preparation tasks', icon: ClipboardDocumentListIcon },
];

export default function AutomaticAssistance() {
  const resource = useApiResource('/automatic-assistance');
  const [filter, setFilter] = useState('ALL');
  const [followUpOnly, setFollowUpOnly] = useState(false);
  const overview = resource.data?.activity ? resource.data : null;
  const activity = overview?.activity || [];
  const shown = activity.filter(item => (filter === 'ALL' || item.category === filter)
    && (!followUpOnly || item.needsAttention));

  return <Layout title="Updates & follow-ups">
    <div className="space-y-4">
      <PageHeader title="Updates & follow-ups"
        subtitle="Automatic actions for inquiries and events you handle."
        action={<>
          <Link className="btn-outline" to="/coordinator/follow-ups">Manage reminders</Link>
          <button type="button" className="btn-outline" onClick={resource.reload}><ArrowPathIcon className="h-4 w-4" aria-hidden="true" />Refresh</button>
        </>} />

      {resource.error && <p role="alert" className="surface p-5 text-rose-700">Recent activity could not be loaded. Refresh to try again.</p>}
      <section className="surface overflow-hidden" aria-labelledby="assistance-history">
        <div className="flex flex-wrap items-center justify-between gap-3 border-b border-slate-200 px-4 py-3">
          <div><h2 id="assistance-history" className="font-semibold text-slate-900">Activity log</h2>
            <p className="mt-1 text-xs text-slate-600">{overview ? `${shown.length} of ${activity.length} recent actions` : 'Latest 50 recorded actions'}</p></div>
          <div className="flex flex-wrap items-center gap-x-4 gap-y-2 text-sm">
            <label className="flex items-center gap-2">Category
              <select value={filter} onChange={event => setFilter(event.target.value)}>
                <option value="ALL">All activity</option>
                {groups.map(group => <option key={group.key} value={group.key}>{group.title}</option>)}
              </select>
            </label>
            <label className="flex min-h-11 items-center gap-2">
              <input type="checkbox" checked={followUpOnly} onChange={event => setFollowUpOnly(event.target.checked)} />Needs follow-up only
            </label>
          </div>
        </div>
        {resource.loading && <p role="status" className="p-6 text-sm text-slate-600">Loading recent actions…</p>}
        {!resource.loading && !resource.error && !shown.length && <div className="px-4 py-5 text-sm text-slate-600">
          {activity.length ? 'No actions match these filters.' : 'No automatic actions have been recorded for your work yet.'}
        </div>}
        <ol className="divide-y divide-slate-100">{shown.map(item => {
          const group = groups.find(group => group.key === item.category);
          const Icon = group?.icon || CheckCircleIcon;
          return <li key={item.id} className="flex items-start gap-3 px-4 py-3">
            <span className={'mt-0.5 rounded-full p-2 ' + (item.needsAttention ? 'bg-amber-50 text-amber-800' : 'bg-indigo-50 text-indigo-700')}><Icon className="h-4 w-4" aria-hidden="true" /></span>
            <div className="min-w-0 flex-1">
              <div className="flex flex-wrap items-baseline justify-between gap-2"><h3 className="text-sm font-semibold text-slate-900">{item.title}</h3><time dateTime={item.createdAt} className="text-xs text-slate-500">{new Date(item.createdAt).toLocaleString()}</time></div>
              <p className="mt-1 text-sm leading-relaxed text-slate-600">{item.detail}</p>
              <div className="mt-3 flex flex-wrap items-center gap-3 text-xs">
                {item.needsAttention && <span className="rounded-full bg-amber-50 px-2 py-1 font-medium text-amber-900">Coordinator follow-up needed</span>}
                <Link className="font-semibold text-indigo-700 hover:underline" to={item.eventId ? '/coordinator/events/' + item.eventId + '?tab=' + (item.category === 'PREPARATION' ? 'tasks' : 'vendors') : '/coordinator/inquiries/' + item.inquiryId}>{item.eventId ? 'View event' : 'View inquiry'} →</Link>
              </div>
            </div>
          </li>;
        })}</ol>
      </section>
      {overview && <details className="surface p-5 text-sm">
        <summary className="cursor-pointer font-semibold text-slate-700">Automation rules</summary>
        <div className="mt-4 space-y-3 leading-relaxed text-slate-600">
          <p>Vendor offers allow {overview.vendorHours} hours for a response. The system tries up to three replacement vendors, in recommended order, before asking the coordinator to step in. Offers already issued keep their recorded deadlines.</p>
          <p>{overview.remindersEnabled ? 'Booking reminders run every ' + overview.reminderHours + ' hours, with up to ' + overview.reminderLimit + ' reminders per outstanding action before personal follow-up is requested.' : 'Automatic booking reminders are currently disabled.'} You can pause or resume reminders for each inquiry you handle.</p>
          <p>The system adds missing preparation tasks and keeps your existing tasks and changes.</p>
          <p>The administrator can check email delivery if a reminder has not arrived.</p>
          <Link className="inline-block font-semibold text-indigo-700 underline" to="/coordinator/follow-ups">View reminder schedules and pause controls</Link>
        </div>
      </details>}
    </div>
  </Layout>;
}
