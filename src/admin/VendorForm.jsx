import { useState, useEffect } from 'react';
import { useNavigate, useParams } from 'react-router-dom';
import Layout from '../components/Layout';
import { useApp } from '../context/AppContext';
import { useToast } from '../context/ToastContext';
import api from '../api/axios';
import { vendorUpdate } from '../utils/vendors';

export default function VendorForm() {
  const { id } = useParams();
  const navigate = useNavigate();
  const isEdit = !!id;
  const { createVendor } = useApp();
  const { showToast } = useToast();

  const [form, setForm] = useState({
    username: '',
    email: '',
    password: '',
    fullName: '',
    companyName: '',
    serviceCategory: 'av',
    phone: '',
    description: '',
    insuranceExpiryDate: '',
    isActive: true
  });

  const [loading, setLoading] = useState(false);
  const [fetching, setFetching] = useState(isEdit);
  const [loaded, setLoaded] = useState(!isEdit);
  const [error, setError] = useState('');
  const [categories, setCategories] = useState([]);

  useEffect(() => {
    api.get('/vendors/service-categories')
      .then((response) => setCategories(response.data || []))
      .catch(() => setError('Could not load service categories.'));
  }, []);

  useEffect(() => {
    if (!isEdit) return;
    let cancelled = false;
    setFetching(true);
    setLoaded(false);
    api.get(`/vendors/${id}`).then(({ data }) => {
      if (!cancelled) {
        setForm(previous => ({ ...previous, ...data, insuranceExpiryDate: data.insuranceExpiryDate || '', description: data.description || '', phone: data.phone || '', email: data.email || '' }));
        setLoaded(true);
      }
    }).catch(err => {
      if (!cancelled) setError(err.response?.data?.message || 'Could not load vendor.');
    }).finally(() => { if (!cancelled) setFetching(false); });
    return () => { cancelled = true; };
  }, [id, isEdit]);

  const handleChange = (e) => {
    setForm({...form, [e.target.name]: e.target.value});
  };

  const handleSubmit = async (e) => {
    e.preventDefault();
    setLoading(true);
    setError('');

    try {
      if (isEdit) {
        await api.put(`/vendors/${id}`, vendorUpdate(form));
        navigate(`/admin/vendors/${id}`);
      } else {
        await createVendor({
          username: form.username,
          email: form.email,
          password: form.password,
          fullName: form.fullName,
          companyName: form.companyName,
          serviceCategory: form.serviceCategory,
          phone: form.phone,
          description: form.description,
          insuranceExpiryDate: form.insuranceExpiryDate || null
        });
        showToast(`${form.companyName} was added. The vendor can sign in now as ${form.username} using the password you entered. A password setup email was queued.`, 'success', 6000);
        navigate('/admin/vendors');
      }
    } catch (err) {
      setError(err.response?.data?.message || 'Failed to save vendor');
    } finally {
      setLoading(false);
    }
  };

  return (
    <Layout title={isEdit ? 'Edit Vendor' : 'Add Vendor'}>
      <div className="max-w-2xl mx-auto">
        <div className="mb-6 flex items-center gap-4">
          <button
            onClick={() => navigate('/admin/vendors')}
            className="text-gray-500 hover:text-gray-700"
          >
            ← Back
          </button>
          <h1 className="text-2xl font-bold text-gray-800">
            {isEdit ? 'Edit Vendor' : 'Add New Vendor'}
          </h1>
        </div>

        {fetching && <p role="status">Loading vendor…</p>}
        <form onSubmit={handleSubmit} className="bg-white rounded-xl shadow p-6 space-y-4">
          {error && (
            <div className="bg-red-100 text-red-700 p-3 rounded-lg">{error}</div>
          )}

          {!isEdit && (
            <>
              <div>
                <label className="block text-sm font-medium text-gray-700 mb-1" htmlFor="vendor-username">Username *</label>
                <input
                  id="vendor-username"
                  type="text"
                  name="username"
                  value={form.username}
                  onChange={handleChange}
                  className="w-full px-4 py-2 border rounded-lg focus:ring-2 focus:ring-indigo-500"
                  required
                />
              </div>
              <div>
                <label className="block text-sm font-medium text-gray-700 mb-1" htmlFor="vendor-email">Email *</label>
                <input
                  id="vendor-email"
                  type="email"
                  name="email"
                  value={form.email}
                  onChange={handleChange}
                  className="w-full px-4 py-2 border rounded-lg focus:ring-2 focus:ring-indigo-500"
                  required
                />
              </div>
              <div>
                <label className="block text-sm font-medium text-gray-700 mb-1" htmlFor="vendor-password">Password *</label>
                <input
                  id="vendor-password"
                  type="password"
                  name="password"
                  value={form.password}
                  onChange={handleChange}
                  className="w-full px-4 py-2 border rounded-lg focus:ring-2 focus:ring-indigo-500"
                  required
                  minLength={12}
                  maxLength={72}
                  pattern="[ -~]{12,72}"
                  title="Use 12 to 72 characters"
                />
              </div>
              <div>
                <label className="block text-sm font-medium text-gray-700 mb-1" htmlFor="vendor-full-name">Full Name *</label>
                <input
                  id="vendor-full-name"
                  type="text"
                  name="fullName"
                  value={form.fullName}
                  onChange={handleChange}
                  className="w-full px-4 py-2 border rounded-lg focus:ring-2 focus:ring-indigo-500"
                  required
                />
              </div>
            </>
          )}
          {isEdit && <div>
            <label className="block text-sm font-medium text-gray-700 mb-1" htmlFor="vendor-email">Email *</label>
            <input id="vendor-email" type="email" name="email" value={form.email} onChange={handleChange} required className="w-full px-4 py-2 border rounded-lg" />
          </div>}
          <div>
            <label className="block text-sm font-medium text-gray-700 mb-1" htmlFor="vendor-company-name">Company Name *</label>
            <input
              id="vendor-company-name"
              type="text"
              name="companyName"
              value={form.companyName}
              onChange={handleChange}
              className="w-full px-4 py-2 border rounded-lg focus:ring-2 focus:ring-indigo-500"
              required
            />
          </div>

          <div>
            <label className="block text-sm font-medium text-gray-700 mb-1" htmlFor="vendor-service-category">Service Category *</label>
            <select
              id="vendor-service-category"
              name="serviceCategory"
              value={form.serviceCategory}
              onChange={handleChange}
              className="w-full px-4 py-2 border rounded-lg focus:ring-2 focus:ring-indigo-500"
              required
            >
              {categories.map(category => (
                <option key={category} value={category}>{category.replaceAll('_', ' ').toUpperCase()}</option>
              ))}
            </select>
          </div>

          <div>
            <label className="block text-sm font-medium text-gray-700 mb-1" htmlFor="vendor-phone">Phone</label>
            <input
              id="vendor-phone"
              type="text"
              name="phone"
              value={form.phone}
              onChange={handleChange}
              className="w-full px-4 py-2 border rounded-lg focus:ring-2 focus:ring-indigo-500"
            />
          </div>

          <div>
            <label className="block text-sm font-medium text-gray-700 mb-1" htmlFor="vendor-insurance-expiry-date">Insurance expiry date</label>
            <input
              id="vendor-insurance-expiry-date"
              type="date"
              name="insuranceExpiryDate"
              value={form.insuranceExpiryDate}
              onChange={handleChange}
              className="w-full px-4 py-2 border rounded-lg focus:ring-2 focus:ring-indigo-500"
            />
          </div>

          <div>
            <label className="block text-sm font-medium text-gray-700 mb-1" htmlFor="vendor-description">Description</label>
            <textarea
              id="vendor-description"
              name="description"
              rows="3"
              value={form.description}
              onChange={handleChange}
              className="w-full px-4 py-2 border rounded-lg focus:ring-2 focus:ring-indigo-500"
              placeholder="Services offered, experience, etc."
            />
          </div>

          <div className="flex items-center gap-4 pt-4 border-t">
            <button
              type="submit"
              disabled={loading || fetching || !loaded || !categories.length}
              className="bg-indigo-600 hover:bg-indigo-700 text-white px-6 py-2 rounded-lg font-medium disabled:opacity-50"
            >
              {loading ? 'Saving...' : isEdit ? 'Update Vendor' : 'Create Vendor'}
            </button>
            <button
              type="button"
              onClick={() => navigate('/admin/vendors')}
              className="text-gray-500 hover:text-gray-700"
            >
              Cancel
            </button>
          </div>
        </form>
      </div>
    </Layout>
  );
}
