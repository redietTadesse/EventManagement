import { useEffect, useRef, useState } from 'react';
import { Link } from 'react-router-dom';
import { UserIcon, BuildingOfficeIcon, CheckCircleIcon } from '@heroicons/react/24/outline';
import api from '../api/axios';
import FaydaVerifiedBadge from './FaydaVerifiedBadge';
import { faydaAuthorizationUrl } from '../utils/faydaRedirect';

const faydaAttemptKey = 'aicc.fayda.application.attempt';
const faydaDraftKey = 'aicc.fayda.application.draft';
const faydaCompletionKey = 'aicc.fayda.application.completion';
const faydaMessageKey = 'aicc.fayda.application.message';

function readSessionJson(key) {
  try {
    return JSON.parse(sessionStorage.getItem(key) || 'null');
  } catch {
    sessionStorage.removeItem(key);
    return null;
  }
}

const normalizeEmail = (email) => (email || '').trim().toLowerCase();

export default function VendorApplication() {
  const [submitted, setSubmitted] = useState(null);
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState('');
  const [serviceCategories, setServiceCategories] = useState([]);
  const [faydaStarting, setFaydaStarting] = useState(false);
  const [faydaCompletion, setFaydaCompletion] = useState(() => readSessionJson(faydaCompletionKey));
  const [faydaMessage, setFaydaMessage] = useState(() => sessionStorage.getItem(faydaMessageKey) || '');
  const emailInputRef = useRef(null);

  useEffect(() => {
    let active = true;
    api.get('/vendors/service-categories')
      .then((response) => { if (active) setServiceCategories(response.data || []); })
      .catch(() => { if (active) setError('Could not load service categories. Please refresh and try again.'); });
    return () => { active = false; };
  }, []);

  const [formData, setFormData] = useState(() => {
    const draft = readSessionJson(faydaDraftKey) || {};
    delete draft.password;
    const completion = readSessionJson(faydaCompletionKey);
    return {
      companyName: '',
      contactPerson: '',
      email: draft?.email || completion?.email || '',
      phone: '',
      serviceCategory: '',
      description: '',
      website: '',
      establishedYear: '',
      ...draft,
    };
  });

  const handleChange = (e) => {
    const { name, value } = e.target;
    setFormData(current => ({ ...current, [name]: value }));
    if (name === 'email' && faydaCompletion && normalizeEmail(value) !== faydaCompletion.email) {
      sessionStorage.removeItem(faydaCompletionKey);
      setFaydaCompletion(null);
      const message = 'Email changed. Complete Fayda verification again if you want to include it.';
      sessionStorage.setItem(faydaMessageKey, message);
      setFaydaMessage(message);
    }
  };

  const startFayda = async () => {
    if (!emailInputRef.current?.reportValidity()) return;

    setFaydaStarting(true);
    setFaydaMessage('');
    sessionStorage.removeItem(faydaMessageKey);
    try {
      const { data } = await api.post('/vendor-applications/fayda/start', { email: formData.email.trim() });
      const authorizationUrl = faydaAuthorizationUrl(data.authorizationUrl, window.location.origin);
      sessionStorage.setItem(faydaDraftKey, JSON.stringify(formData));
      sessionStorage.setItem(faydaAttemptKey, JSON.stringify({
        state: data.state,
        ticket: data.ticket,
        email: normalizeEmail(formData.email),
      }));
      sessionStorage.removeItem(faydaCompletionKey);
      window.location.assign(authorizationUrl);
    } catch (err) {
      const message = err.response?.data?.message || err.message || 'Could not open the Fayda sandbox. Please try again.';
      sessionStorage.setItem(faydaMessageKey, message);
      setFaydaMessage(message);
    } finally {
      setFaydaStarting(false);
    }
  };

  const handleSubmit = async (e) => {
    e.preventDefault();
    setLoading(true);
    setError('');

    try {
      const payload = {
        ...formData,
        establishedYear: formData.establishedYear ? Number(formData.establishedYear) : null,
        website: formData.website || null,
      };
      if (faydaCompletion && normalizeEmail(formData.email) === faydaCompletion.email) {
        payload.fayda = {
          code: faydaCompletion.code,
          state: faydaCompletion.state,
          ticket: faydaCompletion.ticket,
        };
      }
      let response;
      let faydaFailed = false;
      try {
        response = await api.post('/vendor-applications', payload);
      } catch (err) {
        const code = err.response?.data?.code;
        if (!payload.fayda || !['FAYDA_VERIFICATION_FAILED', 'FAYDA_DISABLED'].includes(code)) throw err;
        faydaFailed = true;
        delete payload.fayda;
        sessionStorage.removeItem(faydaCompletionKey);
        setFaydaCompletion(null);
        setFaydaMessage('Fayda could not be confirmed. You can submit without it.');
        response = await api.post('/vendor-applications', payload);
      }
      sessionStorage.removeItem(faydaAttemptKey);
      sessionStorage.removeItem(faydaDraftKey);
      sessionStorage.removeItem(faydaCompletionKey);
      sessionStorage.removeItem(faydaMessageKey);
      setSubmitted({ ...response.data, faydaVerified: Boolean(payload.fayda), faydaFailed });
    } catch (err) {
      const data = err.response?.data;
      if (faydaCompletion) {
        sessionStorage.removeItem(faydaCompletionKey);
        setFaydaCompletion(null);
        const message = 'Fayda verification could not be confirmed. You can try it again or submit without it.';
        sessionStorage.setItem(faydaMessageKey, message);
        setFaydaMessage(message);
      }
      setError(
        (data && (data.message || data.error)) ||
          'Failed to submit application. Please try again.'
      );
    } finally {
      setLoading(false);
    }
  };

  if (submitted) {
    return (
      <div className="min-h-screen bg-gray-50 flex items-center justify-center px-4">
        <div className="max-w-md w-full bg-white rounded-xl shadow-lg p-8 text-center">
          <CheckCircleIcon className="h-16 w-16 text-indigo-500 mx-auto mb-4" />
          <h2 className="text-2xl font-bold text-gray-800 mb-2">Application Submitted!</h2>
          {submitted.faydaVerified && <p role="status" className="mb-4"><FaydaVerifiedBadge /></p>}
          {submitted.faydaFailed && <p role="status" className="mb-4 text-sm text-amber-900">Fayda could not be confirmed. Your application was submitted without it.</p>}
          <p className="text-gray-600 mb-6">
            {submitted.message ||
              'Thank you for your interest in becoming a vendor at AICC. An administrator will review your application before you can sign in.'}
          </p>
          {submitted.username && (
            <p className="text-sm text-gray-500 mb-6">
              Your username will be <span className="font-medium text-gray-800">{submitted.username}</span> after approval.
            </p>
          )}
          <Link
            to="/"
            className="inline-block bg-indigo-600 hover:bg-indigo-700 text-white px-6 py-2 rounded-lg font-medium"
          >
            Return to Home
          </Link>
          <Link to="/vendor-application/verify-email" className="ml-4 text-sm text-indigo-700">Resend verification email</Link>
        </div>
      </div>
    );
  }

  return (
    <div className="min-h-screen bg-gray-50 py-12 px-4">
      <div className="max-w-2xl mx-auto">
        <div className="text-center mb-8">
          <BuildingOfficeIcon className="h-12 w-12 text-indigo-600 mx-auto mb-4" />
          <h1 className="text-3xl font-bold text-gray-800 mb-2">Become a Vendor at AICC</h1>
          <p className="text-gray-600">
            Join our network of trusted service providers and showcase your services at the Addis International Convention Center.
          </p>
        </div>

        <div className="bg-white rounded-xl shadow-lg p-8">
          {error && (
            <div className="bg-red-50 border border-red-200 text-red-700 px-4 py-3 rounded-lg mb-6">
              {error}
            </div>
          )}

          <form onSubmit={handleSubmit} className="space-y-6">
            {/* Company Information */}
            <div>
              <h3 className="text-lg font-semibold text-gray-800 mb-4 flex items-center gap-2">
                <UserIcon className="h-5 w-5 text-indigo-600" />
                Company Information
              </h3>
              <div className="space-y-4">
                <div>
                  <label htmlFor="vendor-application-company-name" className="block text-sm font-medium text-gray-700 mb-1">
                    Company Name *
                  </label>
                  <input
                    id="vendor-application-company-name"
                    type="text"
                    name="companyName"
                    required
                    value={formData.companyName}
                    onChange={handleChange}
                    className="w-full px-4 py-2 border border-gray-300 rounded-lg focus:ring-2 focus:ring-indigo-500 focus:border-indigo-500"
                    placeholder="e.g., ABC Catering Services"
                  />
                </div>

                <div>
                  <label htmlFor="vendor-application-contact-person" className="block text-sm font-medium text-gray-700 mb-1">
                    Contact Person *
                  </label>
                  <input
                    id="vendor-application-contact-person"
                    type="text"
                    name="contactPerson"
                    required
                    value={formData.contactPerson}
                    onChange={handleChange}
                    className="w-full px-4 py-2 border border-gray-300 rounded-lg focus:ring-2 focus:ring-indigo-500 focus:border-indigo-500"
                    placeholder="Full name of primary contact"
                  />
                </div>

                <div className="grid grid-cols-1 md:grid-cols-2 gap-4">
                  <div>
                    <label htmlFor="vendor-application-email" className="block text-sm font-medium text-gray-700 mb-1">
                      Email *
                    </label>
                    <input
                      id="vendor-application-email"
                      type="email"
                      name="email"
                      required
                      ref={emailInputRef}
                      value={formData.email}
                      onChange={handleChange}
                      className="w-full px-4 py-2 border border-gray-300 rounded-lg focus:ring-2 focus:ring-indigo-500 focus:border-indigo-500"
                      placeholder="contact@company.com"
                    />
                  </div>

                  <div>
                    <label htmlFor="vendor-application-phone" className="block text-sm font-medium text-gray-700 mb-1">
                      Phone *
                    </label>
                    <input
                      id="vendor-application-phone"
                      type="tel"
                      name="phone"
                      required
                      value={formData.phone}
                      onChange={handleChange}
                      className="w-full px-4 py-2 border border-gray-300 rounded-lg focus:ring-2 focus:ring-indigo-500 focus:border-indigo-500"
                    placeholder="+251 911 123 456"
                    maxLength={20}
                  />
                  </div>
                </div>

                <section className="rounded-lg border border-slate-200 bg-slate-50 p-4" aria-label="Optional Fayda verification">
                  <h4 className="font-medium text-slate-800">Optional Fayda identity check</h4>
                  <p id="vendor-application-fayda-help" className="mt-1 text-sm text-slate-600">
                    Enter your application email above before opening Fayda. AICC uses it to link the sandbox check to your application. Admins can see whether the check was completed.
                  </p>
                  {faydaCompletion && normalizeEmail(formData.email) === faydaCompletion.email ? (
                    <div className="mt-3 flex flex-wrap items-center gap-3">
                      <p role="status" className="text-sm text-indigo-700">Fayda returned successfully. Submit to finish verification.</p>
                      <button
                        type="button"
                        className="text-sm text-slate-600 underline"
                        onClick={() => {
                          sessionStorage.removeItem(faydaCompletionKey);
                          setFaydaCompletion(null);
                          setFaydaMessage('');
                        }}
                      >
                        Continue without Fayda
                      </button>
                    </div>
                  ) : (
                    <button
                      type="button"
                      aria-describedby="vendor-application-fayda-help"
                      disabled={faydaStarting || loading}
                      className="btn-outline mt-3"
                      onClick={startFayda}
                    >
                      {faydaStarting ? 'Opening Fayda…' : 'Verify with Fayda (optional)'}
                    </button>
                  )}
                  {faydaMessage && <p role="status" className="mt-2 text-sm text-slate-700">{faydaMessage}</p>}
                </section>

                <p className="text-sm text-slate-600">
                  After submitting, you’ll get an email link to verify your address and choose your password.
                  {' '}<Link to="/vendor-application/verify-email" className="text-indigo-700 underline">Resend verification email</Link>
                </p>

                <div>
                  <label htmlFor="vendor-application-service-category" className="block text-sm font-medium text-gray-700 mb-1">
                    Service Category *
                  </label>
                  <select
                    id="vendor-application-service-category"
                    name="serviceCategory"
                    required
                    value={formData.serviceCategory}
                    onChange={handleChange}
                    className="w-full px-4 py-2 border border-gray-300 rounded-lg focus:ring-2 focus:ring-indigo-500 focus:border-indigo-500"
                  >
                    <option value="">Select a category</option>
                    {serviceCategories.map(cat => (
                      <option key={cat} value={cat}>
                        {cat.replace(/_/g, ' ').toLowerCase().replace(/\b\w/g, l => l.toUpperCase())}
                      </option>
                    ))}
                  </select>
                </div>

                <div className="grid grid-cols-1 md:grid-cols-2 gap-4">
                  <div>
                    <label htmlFor="vendor-application-website" className="block text-sm font-medium text-gray-700 mb-1">
                      Website (optional)
                    </label>
                    <input
                      id="vendor-application-website"
                      type="text"
                      name="website"
                      value={formData.website}
                      onChange={handleChange}
                      className="w-full px-4 py-2 border border-gray-300 rounded-lg focus:ring-2 focus:ring-indigo-500 focus:border-indigo-500"
                      placeholder="yourcompany.com"
                    />
                  </div>

                  <div>
                    <label htmlFor="vendor-application-established-year" className="block text-sm font-medium text-gray-700 mb-1">
                      Year Established (optional)
                    </label>
                    <input
                      id="vendor-application-established-year"
                      type="number"
                      name="establishedYear"
                      value={formData.establishedYear}
                      onChange={handleChange}
                      min="1900"
                      max={new Date().getFullYear()}
                      className="w-full px-4 py-2 border border-gray-300 rounded-lg focus:ring-2 focus:ring-indigo-500 focus:border-indigo-500"
                      placeholder="e.g., 2015"
                    />
                  </div>
                </div>
              </div>
            </div>

            {/* Description */}
            <div>
              <label htmlFor="vendor-application-description" className="block text-sm font-medium text-gray-700 mb-1">
                Company Description *
              </label>
              <textarea
                id="vendor-application-description"
                name="description"
                required
                value={formData.description}
                onChange={handleChange}
                rows={4}
                className="w-full px-4 py-2 border border-gray-300 rounded-lg focus:ring-2 focus:ring-indigo-500 focus:border-indigo-500"
                placeholder="Tell us about your company, your services, and what makes you unique..."
              />
            </div>

            {/* Submit */}
            <div className="flex items-center justify-between pt-4">
              <Link to="/" className="text-gray-600 hover:text-gray-800">
                Cancel
              </Link>
              <button
                type="submit"
                disabled={loading}
                className="bg-indigo-600 hover:bg-indigo-700 disabled:bg-indigo-400 text-white px-8 py-2 rounded-lg font-medium transition-colors"
              >
                {loading ? 'Submitting...' : 'Submit Application'}
              </button>
            </div>
          </form>
        </div>

        <div className="mt-8 text-center text-sm text-gray-500">
          <p>Already a vendor? <Link to="/login" className="text-indigo-700 underline">Log in here</Link></p>
        </div>
      </div>
    </div>
  );
}
