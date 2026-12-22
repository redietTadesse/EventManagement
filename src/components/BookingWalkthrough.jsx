const steps = [
  ['Send an inquiry', 'Tell us your preferred dates, how many guests you expect, and what you need.'],
  ['Review your proposal', 'Your coordinator sends a proposal with the venue and pricing. You can accept it or ask for changes.'],
  ['Confirm your booking', 'Sign the agreement and submit your payment receipt. Your coordinator checks the receipt and reserves the venue.'],
];

export default function BookingWalkthrough() {
  return <ol className="lp-steps">
    {steps.map(([title, description], index) => <li key={title}>
      <span className="lp-step-index" aria-hidden="true">{String(index + 1).padStart(2, '0')}</span>
      <h3>{title}</h3>
      <p>{description}</p>
    </li>)}
  </ol>;
}
